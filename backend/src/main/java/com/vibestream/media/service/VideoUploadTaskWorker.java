package com.vibestream.media.service;

import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.MediaWorkMapper;
import com.vibestream.media.mapper.MediaWorkMapper.Job;
import com.vibestream.media.mapper.UploadMapper;
import com.vibestream.notification.service.NotificationWriteService;
import com.vibestream.user.mapper.AppUserMapper;
import com.vibestream.video.mapper.VideoPublishMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.time.Duration;
import java.util.concurrent.*;

@Slf4j
@Component
@RequiredArgsConstructor
public class VideoUploadTaskWorker {
    @org.springframework.beans.factory.annotation.Value("${vibestream.jobs.media-enabled:true}")
    private boolean mediaJobsEnabled = true;
    private final MediaWorkMapper work;
    private final UploadMapper uploads;
    private final VideoPublishMapper videos;
    private final AppUserMapper users;
    private final NotificationWriteService notifications;
    private final SubmittedVideoProcessor processor;
    private final TransactionTemplate transactions;
    private final UploadMetrics metrics;
    /** 并发度可配置：每个任务会起 ffmpeg 子进程，线程数要与 CPU 余量匹配。 */
    private Semaphore slots;
    private ExecutorService pool;
    private final ConcurrentMap<Job, Thread> active = new ConcurrentHashMap<>();
    @Value("${storage.processing.max-attempts:3}")
    private int maxAttempts = 3;

    @Value("${storage.processing.concurrency:4}")
    private int concurrency = 4;

    @jakarta.annotation.PostConstruct
    void initWorkers() {
        // @Value 在构造之后注入，所以线程池延后创建。
        this.slots = new Semaphore(concurrency);
        this.pool = Executors.newFixedThreadPool(concurrency);
    }

    @Scheduled(fixedDelay=2000)
    public void scan() {
        if (!mediaJobsEnabled) return;
        int available = slots.availablePermits();
        for (int i = 0; i < available && slots.tryAcquire(); i++) {
            try {
                pool.execute(() -> {
                    try { runOne(); }
                    catch (RuntimeException error) { log.error("投稿后台执行异常，将由后续扫描恢复", error); }
                    finally { slots.release(); }
                });
            } catch (RejectedExecutionException stopped) {
                slots.release();
                return;
            }
        }
    }

    private Job claim() {
        return transactions.execute(tx -> {
            var job = work.abandoned();
            if (job == null) job = work.queued();
            if (job == null) return null;
            if (job.expired() || job.attempts() >= maxAttempts) {
                String code = job.expired() ? "UPLOAD_TASK_EXPIRED" : "SERVICE_UNAVAILABLE";
                requireOne(work.exhausted(job.id(), job.version(), code));
                notifications.videoProcessingFailed(job.owner(), job.id(), job.version() + 1, code);
                return null;
            }
            requireOne(work.claim(job));
            return job;
        });
    }

    void runOne() {
        Job job = claim();
        if (job == null) return;
        long version = job.version() + 1;
        long startedAt = System.nanoTime();
        // 后台线程没有 HTTP 上下文，用任务里记录的 requestId 还原日志串联。
        if (job.traceId() != null) org.slf4j.MDC.put("requestId", job.traceId());
        active.put(job, Thread.currentThread());
        try {
            var output = processor.process(job);
            transactions.executeWithoutResult(tx -> {
                var actor = users.findProfileById(job.owner());
                if (actor == null || !Integer.valueOf(0).equals(actor.getStatus()))
                    throw new SubmissionException(403, "ACCOUNT_DISABLED", "账号不可用");
                var info = output.info();
                requireOne(uploads.ready(output.file(), job.size(), info.durationMs(), info.width(), info.height()));
                requireOne(uploads.readyAvatar(output.cover(), "image/jpeg", output.coverSize(), output.width(), output.height()));
                requireOne(uploads.associate(output.file()));
                requireOne(uploads.associate(output.cover()));
                requireOne(videos.publishWithCover(job.owner(), output.file(), output.cover(), job.caption()));
                long videoId = videos.idByFile(output.file());
                // 失去执行权则抛出异常，连同此事务中的作品和媒体关联一起回滚。
                requireOne(work.published(job.id(), version, videoId, output.file(), output.cover()));
                if (Math.min(info.width(), info.height()) > 480) videos.enqueueEconomy(output.file());
                notifications.videoPublished(job.owner(), job.id(), version + 1, videoId);
            });
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (Exception error) {
            String code = "SERVICE_UNAVAILABLE";
            boolean temporary = true;
            if (error instanceof SubmissionException business) {
                code = business.getCode();
                temporary = business.getStatus() >= 500;
            } else if (error instanceof S3Exception s3 && (s3.statusCode() == 404 || s3.statusCode() == 412)) {
                code = "MEDIA_INVALID";
                temporary = false;
            } else if (error instanceof SdkException) {
                code = "STORAGE_UNAVAILABLE";
            }
            log.warn("投稿处理未完成 taskId={} version={} code={}", job.id(), version, code, error);
            finishFailure(job, version, code, temporary);
        } finally {
            metrics.recordProcessing(Duration.ofNanos(System.nanoTime() - startedAt));
            org.slf4j.MDC.remove("requestId");
            active.remove(job);
        }
    }

    private void finishFailure(Job job, long version, String code, boolean temporary) {
        metrics.recordFailure(code);
        transactions.executeWithoutResult(tx -> {
            if (temporary && job.attempts() + 1 < maxAttempts) {
                work.retry(job.id(), version, code);
            } else if (work.failed(job.id(), version, code) == 1) {
                notifications.videoProcessingFailed(job.owner(), job.id(), version + 1, code);
            }
        });
    }

    @Scheduled(fixedDelay=20000)
    public void renewLeases() {
        if (!mediaJobsEnabled) return;
        active.forEach((job, thread) -> {
            if (work.renew(job.id(), job.version() + 1) == 0)
                active.computeIfPresent(job, (current, executing) -> {
                    executing.interrupt();
                    return executing;
                });
        });
    }

    private void requireOne(int affected) {
        if (affected != 1) throw new IllegalStateException("投稿状态已变化，无法提交结果");
    }

    @PreDestroy
    public void stop() { pool.shutdownNow(); }
}
