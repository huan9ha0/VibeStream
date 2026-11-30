package com.vibestream.media.service;

import lombok.extern.slf4j.Slf4j;
import com.vibestream.media.mapper.VideoUploadTaskMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@Slf4j
public class MultipartUploadCleanup {
    @org.springframework.beans.factory.annotation.Value("${vibestream.jobs.media-enabled:true}")
    private boolean mediaJobsEnabled = true;
    private final S3Client storage;
    private final String bucket;
    private final VideoUploadTaskMapper tasks;
    private final AtomicBoolean running = new AtomicBoolean();
    private String keyMarker;
    private String uploadMarker;
    private String objectContinuation;

    public MultipartUploadCleanup(S3Client storage, @Value("${storage.bucket:vibestream-media}") String bucket, VideoUploadTaskMapper tasks) {
        this.storage = storage;
        this.bucket = bucket;
        this.tasks = tasks;
    }

    // 任务最多有效24小时。48小时后回收孤儿和放弃的会话，覆盖创建后未保存编号就崩溃的窗口。
    @Scheduled(fixedDelay=60000, initialDelay = 60000)
    public void tick() {
        if (!mediaJobsEnabled) return;
        if (!running.compareAndSet(false, true)) return;
        Thread.startVirtualThread(() -> {
            try {
                try { cleanMultipart(); }
                catch (RuntimeException failure) { log.warn("回收过期分片上传失败，将在后续扫描重试", failure); }
                try {
                    tasks.expireUnsubmitted();
                    cleanSources();
                } catch (RuntimeException failure) {
                    log.warn("回收临时源文件失败，将在后续扫描重试", failure);
                }
            } finally {
                running.set(false);
            }
        });
    }

    private void cleanMultipart() {
        var page = storage.listMultipartUploads(ListMultipartUploadsRequest.builder()
                .bucket(bucket).prefix("uploads/tasks/").maxUploads(100)
                .keyMarker(keyMarker).uploadIdMarker(uploadMarker)
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(10))).build());
        Instant cutoff = Instant.now().minus(Duration.ofHours(48));
        for (var upload : page.uploads()) {
            if (upload.initiated() != null && upload.initiated().isBefore(cutoff)) {
                try {
                    storage.abortMultipartUpload(AbortMultipartUploadRequest.builder().bucket(bucket)
                            .key(upload.key()).uploadId(upload.uploadId())
                            .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(5))).build());
                } catch (S3Exception alreadyRemoved) {
                    if (alreadyRemoved.statusCode() != 404) throw alreadyRemoved;
                }
            }
        }
        keyMarker = Boolean.TRUE.equals(page.isTruncated()) ? page.nextKeyMarker() : null;
        uploadMarker = Boolean.TRUE.equals(page.isTruncated()) ? page.nextUploadIdMarker() : null;
    }

    // 反复枚举对象本身，删除后又出现的迟到上传会在后续扫描再次被发现。
    void cleanSources() {
        var page = storage.listObjectsV2(ListObjectsV2Request.builder().bucket(bucket)
                .prefix("uploads/tasks/").maxKeys(100).continuationToken(objectContinuation)
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(10))).build());
        Instant now = Instant.now();
        for (var object : page.contents()) {
            try { cleanSource(object, now); }
            catch (DataAccessException databaseUnavailable) { throw databaseUnavailable; }
            catch (RuntimeException failure) { log.warn("回收临时源文件失败 key={}", object.key(), failure); }
        }
        objectContinuation = Boolean.TRUE.equals(page.isTruncated()) ? page.nextContinuationToken() : null;
    }

    private void cleanSource(S3Object object, Instant now) {
        if (!object.key().startsWith("uploads/tasks/") || object.lastModified() == null
                || object.lastModified().isAfter(now.minus(Duration.ofMinutes(15)))) return;
        var decision = tasks.sourceCleanupDecision(bucket, object.key());
        if (decision == null || decision.referenced() || Boolean.FALSE.equals(decision.eligible())) return;
        // 无任务记录时保留48小时，避免处理创建/入库尚未确认的孤儿对象。
        if (decision.eligible() == null && object.lastModified().isAfter(now.minus(Duration.ofHours(48)))) return;
        try {
            var current = storage.headObject(HeadObjectRequest.builder().bucket(bucket).key(object.key())
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(5))).build());
            if (current.eTag() == null || current.eTag().isBlank() || !current.eTag().equals(object.eTag())) return;
            storage.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(object.key()).ifMatch(current.eTag())
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(5))).build());
        } catch (S3Exception changed) {
            if (changed.statusCode() != 404 && changed.statusCode() != 412) throw changed;
        }
    }
}
