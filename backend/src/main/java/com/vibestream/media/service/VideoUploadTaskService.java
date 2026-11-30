package com.vibestream.media.service;

import com.vibestream.media.dto.CreateUploadTaskRequest;
import com.vibestream.media.dto.CreateUploadTaskResponse;
import com.vibestream.media.dto.UploadCredentials;
import com.vibestream.media.dto.UploadTaskEvent;
import com.vibestream.media.exception.MediaSigningException;
import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.VideoUploadTaskMapper;
import com.vibestream.user.mapper.AppUserMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import lombok.extern.slf4j.Slf4j;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.UUID;

@Service
@Slf4j
public class VideoUploadTaskService {
    private static final long MULTIPART_THRESHOLD = 16L * 1024 * 1024;
    private static final int PART_SIZE_BYTES = 8 * 1024 * 1024;
    @Value("${storage.multipart.enabled:true}")
    private boolean multipartEnabled = true;

    /**
     * 单文件上限。默认 60 MiB，与「60 秒 × 8 Mbps ≈ 60 MB」对齐——
     * 若仍写 100 MiB，那么任何合法文件（≤8Mbps、≤60s）都到不了 100 MiB，
     * 前端提示与实际能力不一致。
     */
    @Value("${storage.max-bytes:62914560}")
    private long maxBytes = 60L * 1024 * 1024;
    private final VideoUploadTaskMapper tasks;
    private final AppUserMapper users;
    private final String bucket;
    private final S3Presigner presigner;
    private final S3Client storage;
    @Value("${storage.processing.max-attempts:3}")
    private int maxAttempts = 3;

    public VideoUploadTaskService(VideoUploadTaskMapper tasks, AppUserMapper users,
                                  @Value("${storage.bucket:vibestream-media}") String bucket,
                                  S3Presigner presigner, S3Client storage) {
        this.tasks = tasks;
        this.users = users;
        this.bucket = bucket;
        this.presigner = presigner;
        this.storage = storage;
    }

    // 内部结果，供 Controller 区分首次创建 201 和重复请求 200。
    // task 是内部数据库对象，不直接序列化给前端。
    public record Creation(VideoUploadTaskMapper.Task task, boolean created, UploadCredentials upload) {}

    // 不包在长事务中：单条 INSERT 原子提交，冲突后重新查询已提交的任务。
    public Creation create(long userId, CreateUploadTaskRequest request) {
        validate(request);
        var actor = users.findProfileById(userId);
        if (actor == null || !Integer.valueOf(0).equals(actor.getStatus())) {
            throw new SubmissionException(403, "ACCOUNT_DISABLED", "账号不可用");
        }
        String requestId = request.requestId().toString();
        var existing = tasks.findByRequest(userId, requestId);
        if (existing != null) return reuse(existing, request);

        var task = new VideoUploadTaskMapper.Task();
        task.setUserId(userId);
        task.setRequestId(requestId);
        task.setFileName(request.fileName());
        task.setExpectedSize(request.sizeBytes());
        // 记录发起请求的 requestId，后台处理日志沿用它。
        task.setTraceId(org.slf4j.MDC.get("requestId"));
        if (multipartEnabled && request.sizeBytes() >= MULTIPART_THRESHOLD) {
            task.setUploadMode("MULTIPART");
            task.setPartSizeBytes(PART_SIZE_BYTES);
        }
        task.setBucket(bucket);
        task.setObjectKey("uploads/tasks/" + userId + "/" + UUID.randomUUID() + ".mp4");
        try {
            if (tasks.insert(task) != 1) throw new IllegalStateException("上传任务未写入");
        } catch (DuplicateKeyException exception) {
            existing = tasks.findByRequest(userId, requestId);
            // 只有相同请求的唯一键冲突才能复用，不能吞掉其他唯一键冲突。
            if (existing == null) throw exception;
            return reuse(existing, request);
        }
        var saved = tasks.findByRequest(userId, requestId);
        if (saved == null) throw new IllegalStateException("新建上传任务无法读取");
        return result(saved, true);
    }

    // HEAD 在事务外执行；只有最后的条件 UPDATE 是一次短的原子提交。
    public void submit(long userId, long taskId, String rawCaption) {
        String caption = rawCaption == null ? "" : rawCaption.strip();
        int length = caption.codePointCount(0, caption.length());
        if (caption.isBlank() || length > 300) {
            throw new SubmissionException(400, "INVALID_ARGUMENT", "文案须为 1 至 300 个字符");
        }
        var actor = users.findProfileById(userId);
        if (actor == null || !Integer.valueOf(0).equals(actor.getStatus())) {
            throw new SubmissionException(403, "ACCOUNT_DISABLED", "账号不可用");
        }
        var task = tasks.findOwned(userId, taskId);
        if (alreadySubmitted(task, caption)) return;
        if ("MULTIPART".equals(task.getUploadMode()) && task.getSourceEtag() == null) {
            throw new SubmissionException(409, "UPLOAD_NOT_COMPLETE", "请先完成分片合并");
        }
        HeadObjectResponse object;
        try {
            object = storage.headObject(HeadObjectRequest.builder()
                    .bucket(task.getBucket()).key(task.getObjectKey())
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(10))
                            .apiCallAttemptTimeout(Duration.ofSeconds(5)))
                    .build());
        } catch (S3Exception exception) {
            if (exception.statusCode() == 404) {
                throw new SubmissionException(409, "UPLOAD_NOT_COMPLETE", "尚未找到上传文件，请确认上传完成后重试");
            }
            throw storageFailure(exception);
        } catch (SdkException exception) {
            throw storageFailure(exception);
        }
        Long size = object.contentLength();
        if (size != null && size > maxBytes) {
            throw new SubmissionException(413, "FILE_TOO_LARGE", "视频不能超过 " + (maxBytes / (1024 * 1024)) + " MiB");
        }
        if (size == null || size <= 0 || !size.equals(task.getExpectedSize())) {
            throw new SubmissionException(422, "MEDIA_INVALID", "实际文件大小与声明不一致，请重新上传");
        }
        String etag = object.eTag();
        if (etag == null || etag.isBlank() || etag.length() > 128) {
            throw new SubmissionException(503, "STORAGE_UNAVAILABLE", "无法确认上传文件版本，请重试");
        }
        if (tasks.queue(userId, taskId, task.getStateVersion(), etag, caption) == 1) return;
        // HEAD 期间可能发生重复 submit、取消或过期，必须读取最新状态。
        if (alreadySubmitted(tasks.findOwned(userId, taskId), caption)) return;
        throw new SubmissionException(409, "UPLOAD_TASK_CHANGED", "任务状态已变化，请重试");
    }

    private boolean alreadySubmitted(VideoUploadTaskMapper.Task task, String caption) {
        if (task == null) throw new SubmissionException(404, "UPLOAD_TASK_NOT_FOUND", "上传任务不存在");
        if (task.getCaption() != null && !caption.equals(task.getCaption())) {
            throw new SubmissionException(409, "SUBMISSION_CONFLICT", "投稿已提交，不能更改文案");
        }
        if ("CANCELLED".equals(task.getStatus())) {
            throw new SubmissionException(409, "UPLOAD_TASK_CANCELLED", "上传任务已取消");
        }
        // 已发布的相同投稿仍可确认成功，不依赖原上传期限。
        if ("PUBLISHED".equals(task.getStatus()) && task.getCaption() != null) return true;
        if ("EXPIRED".equals(task.getStatus()) || !Boolean.TRUE.equals(task.getFresh())) {
            throw new SubmissionException(410, "UPLOAD_TASK_EXPIRED", "上传任务已过期");
        }
        if (task.getCaption() != null) {
            return switch (task.getStatus()) {
                // FAILED 也只确认曾经接受，不隐式重新处理；恢复必须走 retry。
                case "QUEUED", "PROCESSING", "READY", "FAILED" -> true;
                default -> throw new IllegalStateException("已提交任务状态异常");
            };
        }
        if ("UPLOADING".equals(task.getStatus())) return false;
        // 旧 complete 产生的无文案任务不能冒充新投稿，也不擅自重新排队。
        throw new SubmissionException(409, "SUBMISSION_NOT_SUPPORTED", "此任务未保存投稿文案，请重新创建上传任务");
    }

    private SubmissionException storageFailure(SdkException cause) {
        var failure = new SubmissionException(503, "STORAGE_UNAVAILABLE", "视频存储暂不可用，请稍后重试");
        failure.initCause(cause);
        return failure;
    }

    private Creation reuse(VideoUploadTaskMapper.Task task, CreateUploadTaskRequest request) {
        if (!request.fileName().equals(task.getFileName())
                || !request.sizeBytes().equals(task.getExpectedSize())) {
            throw new SubmissionException(409, "UPLOAD_REQUEST_CONFLICT", "相同请求编号不能用于不同文件");
        }
        if ("CANCELLED".equals(task.getStatus())) {
            throw new SubmissionException(409, "UPLOAD_TASK_CANCELLED", "上传任务已取消，请重新创建");
        }
        if ("EXPIRED".equals(task.getStatus())
                || (task.getExpiresAt() != null
                && !task.getExpiresAt().isAfter(LocalDateTime.now(ZoneOffset.UTC)))) {
            throw new SubmissionException(410, "UPLOAD_TASK_EXPIRED", "上传任务已过期，请重新创建");
        }
        // 仅返回原任务，不重置状态、尝试次数或过期时间。
        return result(task, false);
    }

    private Creation result(VideoUploadTaskMapper.Task task, boolean created) {
        UploadCredentials upload = null;
        if ("UPLOADING".equals(task.getStatus())) {
            if ("MULTIPART".equals(task.getUploadMode())) {
                task = initializeMultipart(task);
                upload = UploadCredentials.multipart(task.getPartSizeBytes());
            } else {
                upload = signUpload(task);
            }
        }
        return new Creation(task, created, upload);
    }

    private VideoUploadTaskMapper.Task initializeMultipart(VideoUploadTaskMapper.Task task) {
        if (task.getMultipartUploadId() != null) return task;
        long version = task.getStateVersion() + 1;
        // 先短暂领取初始化权，再调用存储。网络等待不占数据库事务。
        if (tasks.claimMultipartInitialization(task.getId(), task.getStateVersion()) != 1) {
            var current = tasks.findOwned(task.getUserId(), task.getId());
            if (current != null && "UPLOADING".equals(current.getStatus())
                    && Boolean.TRUE.equals(current.getFresh()) && current.getMultipartUploadId() != null) return current;
            throw new SubmissionException(503, "UPLOAD_INITIALIZING", "上传任务正在准备，请使用原请求编号重试");
        }

        String uploadId;
        try {
            uploadId = storage.createMultipartUpload(CreateMultipartUploadRequest.builder()
                    .bucket(task.getBucket()).key(task.getObjectKey()).contentType("video/mp4")
                    .metadata(java.util.Map.of("vibestream-task-id", task.getId().toString()))
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(10))
                            .apiCallAttemptTimeout(Duration.ofSeconds(5)))
                    .build()).uploadId();
            if (uploadId == null || uploadId.isBlank() || uploadId.length() > 2048) {
                throw new IllegalStateException("对象存储未返回有效的分片上传编号");
            }
        } catch (RuntimeException failure) {
            releaseInitialization(task.getId(), version);
            if (failure instanceof SdkException sdk) throw storageFailure(sdk);
            throw failure;
        }

        // 数据库抛异常时，保存可能已经成功。保留会话供原请求重试确认。
        // 仅在明确更新0行时中止本次创建的会话，防止损坏已被保存的会话。
        if (tasks.saveMultipartUpload(task.getId(), version, uploadId) != 1) {
            try {
                storage.abortMultipartUpload(AbortMultipartUploadRequest.builder()
                        .bucket(task.getBucket()).key(task.getObjectKey()).uploadId(uploadId)
                        .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(5))).build());
            } catch (SdkException failure) {
                log.warn("清理未采用的分片上传失败 taskId={}", task.getId(), failure);
            } finally {
                releaseInitialization(task.getId(), version);
            }
            throw new SubmissionException(409, "UPLOAD_TASK_CHANGED", "任务状态已变化，请重试");
        }
        var current = tasks.findOwned(task.getUserId(), task.getId());
        if (current == null || current.getMultipartUploadId() == null) {
            throw new IllegalStateException("分片上传任务无法读取");
        }
        if (!"UPLOADING".equals(current.getStatus()) || !Boolean.TRUE.equals(current.getFresh())) {
            throw new SubmissionException(409, "UPLOAD_TASK_CHANGED", "任务状态已变化，请重试");
        }
        return current;
    }

    private void releaseInitialization(long taskId, long version) {
        try {
            tasks.releaseMultipartInitialization(taskId, version);
        } catch (RuntimeException failure) {
            log.warn("释放分片初始化权失败，将在到期后恢复 taskId={}", taskId, failure);
        }
    }

    private UploadCredentials signUpload(VideoUploadTaskMapper.Task task) {
        if (task.getExpiresAt() == null) {
            throw new IllegalStateException("待上传任务缺少过期时间");
        }
        Instant deadline = task.getExpiresAt().toInstant(ZoneOffset.UTC);
        // 慢链路上大文件可能传十几分钟，600s 会在中途过期；任务本身 24 小时有效。
        long seconds = Math.min(1800, Duration.between(Instant.now(), deadline).getSeconds());
        if (seconds < 1) {
            throw new SubmissionException(410, "UPLOAD_TASK_EXPIRED", "上传任务即将过期，请重新创建");
        }
        try {
            var signed = presigner.presignPutObject(PutObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofSeconds(seconds))
                    .putObjectRequest(builder -> builder.bucket(task.getBucket())
                            .key(task.getObjectKey()).contentType("video/mp4"))
                    .build());
            // 签名过程也耗时；不返回超过任务期限的凭证。
            if (signed.expiration().isAfter(deadline)) {
                throw new SubmissionException(503, "STORAGE_UNAVAILABLE", "生成上传地址超时，请重试");
            }
            var headers = new LinkedHashMap<String, String>();
            signed.signedHeaders().forEach((name, values) -> {
                // Host 由浏览器根据 URL 自动设置，前端不能手动设置。
                if (!"host".equalsIgnoreCase(name)) headers.put(name, String.join(",", values));
            });
            if (headers.keySet().stream().noneMatch("content-type"::equalsIgnoreCase)) {
                headers.put("Content-Type", "video/mp4");
            }
            return new UploadCredentials(signed.url().toExternalForm(), signed.expiration(),
                    java.util.Map.copyOf(headers));
        } catch (SdkException exception) {
            throw new MediaSigningException(exception);
        }
    }

    public CreateUploadTaskResponse response(Creation creation) {
        var task = creation.task();
        String videoFileId = null;
        CreateUploadTaskResponse.Failure error = null;
        switch (task.getStatus()) {
            case "UPLOADING", "QUEUED", "PROCESSING", "PUBLISHED" -> { }
            case "READY" -> {
                if (task.getVideoFileId() == null) throw new IllegalStateException("就绪任务缺少视频文件编号");
                videoFileId = task.getVideoFileId().toString();
            }
            case "FAILED" -> error = failure(task);
            default -> throw new IllegalStateException("不能返回上传任务状态：" + task.getStatus());
        }
        return new CreateUploadTaskResponse(task.getId().toString(), task.getStatus(),
                creation.upload(), videoFileId, error);
    }

    public UploadTaskEvent event(VideoUploadTaskMapper.Task task) {
        // 过期清理尚未扫描到时，也不能让前端一直等待。
        if (!"CANCELLED".equals(task.getStatus()) && Boolean.FALSE.equals(task.getFresh())) {
            return new UploadTaskEvent("EXPIRED", null, null);
        }
        if ("CANCELLED".equals(task.getStatus()) || "EXPIRED".equals(task.getStatus())) {
            return new UploadTaskEvent(task.getStatus(), null, null);
        }
        var response = response(new Creation(task, false, null));
        return new UploadTaskEvent(response.status(), response.videoFileId(), response.error());
    }

    private CreateUploadTaskResponse.Failure failure(VideoUploadTaskMapper.Task task) {
        String code = task.getErrorCode() == null ? "PROCESSING_FAILED" : task.getErrorCode();
        String message = switch (code) {
            case "MEDIA_INVALID" -> "文件损坏或不是有效的 MP4 视频";
            case "MEDIA_TYPE_UNSUPPORTED" -> "视频编码不受支持，请更换视频";
            case "FILE_TOO_LARGE" -> "视频不能超过 " + (maxBytes / (1024 * 1024)) + " MiB";
            case "STORAGE_UNAVAILABLE" -> "视频存储暂不可用，请稍后重试";
            case "SERVICE_UNAVAILABLE" -> "媒体处理暂不可用，请稍后重试";
            default -> "视频处理失败，请稍后联系管理员";
        };
        boolean temporary = "STORAGE_UNAVAILABLE".equals(code) || "SERVICE_UNAVAILABLE".equals(code);
        boolean retryable = "FAILED".equals(task.getStatus()) && temporary
                && task.getAttemptCount() != null && task.getAttemptCount() < maxAttempts
                && task.getExpiresAt() != null
                && task.getExpiresAt().isAfter(LocalDateTime.now(ZoneOffset.UTC));
        return new CreateUploadTaskResponse.Failure(code, message, retryable);
    }

    private void validate(CreateUploadTaskRequest request) {
        if (request == null || request.requestId() == null) {
            throw new SubmissionException(400, "INVALID_ARGUMENT", "请求编号不能为空");
        }
        String name = request.fileName();
        if (name == null || name.isBlank() || name.length() > 255
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.chars().anyMatch(Character::isISOControl)) {
            throw new SubmissionException(400, "INVALID_ARGUMENT", "文件名无效");
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(".mp4")) {
            // 格式不支持用 415，与 probe 的判定保持一致（422 只用于内容损坏/不合规）。
            throw new SubmissionException(415, "MEDIA_TYPE_UNSUPPORTED", "仅支持 MP4 容器");
        }
        if (request.sizeBytes() == null || request.sizeBytes() <= 0) {
            throw new SubmissionException(400, "INVALID_ARGUMENT", "文件大小必须大于0");
        }
        if (request.sizeBytes() > maxBytes) {
            throw new SubmissionException(413, "FILE_TOO_LARGE", "视频不能超过 " + (maxBytes / (1024 * 1024)) + " MiB");
        }
    }
}
