package com.vibestream.media.service;

import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.VideoUploadTaskMapper;
import com.vibestream.media.mapper.VideoUploadTaskMapper.Task;
import com.vibestream.user.mapper.AppUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.UploadPartPresignRequest;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

@Service
@RequiredArgsConstructor
public class MultipartUploadService {
    public record SignRequest(List<Integer> partNumbers) {}
    public record PartTag(Integer partNumber, String etag) {}
    public record CompleteRequest(List<PartTag> parts) {}
    public record UploadedPart(int partNumber, String etag, long sizeBytes) {}
    public record Progress(boolean completed, List<UploadedPart> parts) {}
    public record PartUrl(int partNumber, String url, Instant expiresAt, Map<String, String> headers) {}
    public record SignedParts(List<PartUrl> items) {}

    private final VideoUploadTaskMapper tasks;
    private final AppUserMapper users;
    private final S3Client storage;
    private final S3Presigner presigner;

    public Progress parts(long owner, long taskId) {
        Task task = owned(owner, taskId);
        if (task.getSourceEtag() != null) return new Progress(true, List.of());
        try {
            return new Progress(false, uploaded(task));
        } catch (S3Exception failure) {
            if (failure.statusCode() == 404) {
                if (completedObject(task) != null) return new Progress(true, List.of());
                throw new SubmissionException(409, "MULTIPART_UPLOAD_GONE", "分片上传已失效，请重新选择文件上传");
            }
            throw unavailable(failure);
        } catch (SdkException failure) { throw unavailable(failure); }
    }

    public SignedParts sign(long owner, long taskId, SignRequest request) {
        Task task = owned(owner, taskId);
        requireUploading(task);
        if (task.getSourceEtag() != null) throw new SubmissionException(409, "UPLOAD_ALREADY_COMPLETED", "文件已合并");
        if (request == null || request.partNumbers() == null || request.partNumbers().isEmpty()
                || request.partNumbers().size() > 3) throw invalid("每次获取1至3个分片地址");
        var unique = new HashSet<Integer>();
        for (Integer number : request.partNumbers()) {
            if (number == null || number < 1 || number > count(task) || !unique.add(number)) throw invalid("分片编号无效或重复");
        }
        Instant deadline = task.getExpiresAt().toInstant(ZoneOffset.UTC);
        // 单个分片也要能扛住慢链路；任务本身 24 小时有效。
        long seconds = Math.min(1800, Duration.between(Instant.now(), deadline).getSeconds());
        if (seconds < 1) throw new SubmissionException(410, "UPLOAD_TASK_EXPIRED", "上传任务已过期");
        var items = new ArrayList<PartUrl>();
        try {
            for (int number : request.partNumbers()) {
                var signed = presigner.presignUploadPart(UploadPartPresignRequest.builder()
                        .signatureDuration(Duration.ofSeconds(seconds))
                        .uploadPartRequest(r -> r.bucket(task.getBucket()).key(task.getObjectKey())
                                .uploadId(task.getMultipartUploadId()).partNumber(number)).build());
                if (signed.expiration().isAfter(deadline)) throw new SubmissionException(503, "STORAGE_UNAVAILABLE", "签名超时，请重试");
                var headers = new LinkedHashMap<String, String>();
                signed.signedHeaders().forEach((name, values) -> {
                    if (!"host".equalsIgnoreCase(name) && !"content-length".equalsIgnoreCase(name))
                        headers.put(name, String.join(",", values));
                });
                items.add(new PartUrl(number, signed.url().toExternalForm(), signed.expiration(), headers));
            }
        } catch (SdkException failure) { throw unavailable(failure); }
        return new SignedParts(items);
    }

    public void complete(long owner, long taskId, CompleteRequest request) {
        Task task = owned(owner, taskId);
        if (task.getSourceEtag() != null) return;
        requireUploading(task);
        // 上次合并可能已成功，但响应或数据库确认丢失。先核对实际对象。
        var object = completedObject(task);
        if (object == null) {
            var manifest = validateManifest(task, request);
            try {
                var actual = uploaded(task);
                if (actual.size() != count(task)) throw invalid("分片尚未全部上传");
                for (int i = 0; i < actual.size(); i++) {
                    var part = actual.get(i);
                    var expected = manifest.get(i);
                    if (part.partNumber() != expected.partNumber() || part.sizeBytes() != size(task, i + 1)
                            || !part.etag().equals(expected.etag())) throw invalid("分片大小或版本不一致，请重新查询后重试");
                }
                storage.completeMultipartUpload(CompleteMultipartUploadRequest.builder()
                        .bucket(task.getBucket()).key(task.getObjectKey()).uploadId(task.getMultipartUploadId())
                        .multipartUpload(upload -> upload.parts(manifest.stream().map(part -> CompletedPart.builder()
                                .partNumber(part.partNumber()).eTag(part.etag()).build()).toList()))
                        .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(15))).build());
            } catch (S3Exception failure) {
                // 两个合并请求竞争时，胜出者可能已消耗 uploadId。
                if (failure.statusCode() != 404) throw unavailable(failure);
            } catch (SdkException failure) { throw unavailable(failure); }
            object = completedObject(task);
            if (object == null) throw new SubmissionException(409, "UPLOAD_NOT_COMPLETE", "合并结果尚未确认，请重试");
        }
        if (tasks.markMultipartComplete(owner, taskId, object.eTag()) == 1) return;
        Task current = tasks.findOwned(owner, taskId);
        if (current != null && object.eTag().equals(current.getSourceEtag())
                && !"CANCELLED".equals(current.getStatus()) && !"EXPIRED".equals(current.getStatus())) return;
        throw new SubmissionException(409, "UPLOAD_TASK_CHANGED", "任务状态已变化，请重新查询");
    }

    private List<PartTag> validateManifest(Task task, CompleteRequest request) {
        if (request == null || request.parts() == null || request.parts().size() != count(task)) throw invalid("缺少分片清单");
        for (int i = 0; i < request.parts().size(); i++) {
            var part = request.parts().get(i);
            if (part == null || !Integer.valueOf(i + 1).equals(part.partNumber())
                    || part.etag() == null || part.etag().isBlank() || part.etag().length() > 128)
                throw invalid("分片清单必须按编号连续排列并提供ETag");
        }
        return request.parts();
    }

    private List<UploadedPart> uploaded(Task task) {
        var result = storage.listParts(ListPartsRequest.builder().bucket(task.getBucket()).key(task.getObjectKey())
                .uploadId(task.getMultipartUploadId()).maxParts(1000)
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(10))).build());
        if (Boolean.TRUE.equals(result.isTruncated()) || result.parts().size() > count(task)) throw invalid("分片数量异常");
        var parts = result.parts().stream().map(p -> new UploadedPart(p.partNumber(), p.eTag(), p.size()))
                .sorted(Comparator.comparingInt(UploadedPart::partNumber)).toList();
        if (parts.stream().anyMatch(p -> p.partNumber() < 1 || p.partNumber() > count(task) || p.etag() == null)) throw invalid("分片信息异常");
        return parts;
    }

    private HeadObjectResponse completedObject(Task task) {
        try {
            var object = storage.headObject(HeadObjectRequest.builder().bucket(task.getBucket()).key(task.getObjectKey())
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(10))).build());
            if (!task.getExpectedSize().equals(object.contentLength()) || object.eTag() == null
                    || object.eTag().isBlank() || object.eTag().length() > 128)
                throw invalid("合并后的文件大小不符");
            String boundTask = object.metadata().get("vibestream-task-id");
            // 兼容本阶段之前创建的无元数据会话，存储位置仍由本人任务确定。
            if (boundTask != null && !task.getId().toString().equals(boundTask)) throw invalid("合并文件不属于此任务");
            return object;
        } catch (S3Exception failure) {
            if (failure.statusCode() == 404) return null;
            throw unavailable(failure);
        } catch (SdkException failure) { throw unavailable(failure); }
    }

    private Task owned(long owner, long taskId) {
        var actor = users.findProfileById(owner);
        if (actor == null || !Integer.valueOf(0).equals(actor.getStatus())) throw new SubmissionException(403, "ACCOUNT_DISABLED", "账号不可用");
        Task task = tasks.findOwned(owner, taskId);
        if (task == null) throw new SubmissionException(404, "UPLOAD_TASK_NOT_FOUND", "上传任务不存在");
        if ("CANCELLED".equals(task.getStatus())) throw new SubmissionException(409, "UPLOAD_TASK_CANCELLED", "上传任务已取消");
        if (!"PUBLISHED".equals(task.getStatus()) && !Boolean.TRUE.equals(task.getFresh())) throw new SubmissionException(410, "UPLOAD_TASK_EXPIRED", "上传任务已过期");
        if (!"MULTIPART".equals(task.getUploadMode()) || task.getMultipartUploadId() == null
                || task.getPartSizeBytes() == null || task.getPartSizeBytes() < 5 * 1024 * 1024)
            throw new SubmissionException(409, "MULTIPART_NOT_READY", "此任务尚未准备好分片上传");
        return task;
    }

    private void requireUploading(Task task) {
        if (!"UPLOADING".equals(task.getStatus()) || task.getCaption() != null)
            throw new SubmissionException(409, "UPLOAD_ALREADY_SUBMITTED", "投稿已经提交");
    }

    private int count(Task task) { return (int) ((task.getExpectedSize() + task.getPartSizeBytes() - 1) / task.getPartSizeBytes()); }
    private long size(Task task, int number) { return Math.min(task.getPartSizeBytes(), task.getExpectedSize() - (long) (number - 1) * task.getPartSizeBytes()); }
    private InvalidArgumentException invalid(String message) { return new InvalidArgumentException(message); }
    private SubmissionException unavailable(SdkException cause) {
        var failure = new SubmissionException(503, "STORAGE_UNAVAILABLE", "视频存储暂不可用，请重试");
        failure.initCause(cause);
        return failure;
    }
}
