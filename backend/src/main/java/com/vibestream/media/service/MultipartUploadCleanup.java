package com.vibestream.media.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@Slf4j
public class MultipartUploadCleanup {
    private final S3Client storage;
    private final String bucket;
    private final AtomicBoolean running = new AtomicBoolean();
    private String keyMarker;
    private String uploadMarker;

    public MultipartUploadCleanup(S3Client storage, @Value("${storage.bucket:vibestream-media}") String bucket) {
        this.storage = storage;
        this.bucket = bucket;
    }

    // 任务最多有效24小时。48小时后回收孤儿和放弃的会话，覆盖创建后未保存编号就崩溃的窗口。
    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void tick() {
        if (!running.compareAndSet(false, true)) return;
        Thread.startVirtualThread(() -> {
            try {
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
            } catch (RuntimeException failure) {
                log.warn("回收过期分片上传失败，将在后续扫描重试", failure);
            } finally {
                running.set(false);
            }
        });
    }
}
