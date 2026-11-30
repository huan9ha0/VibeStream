package com.vibestream.media.service;

import com.vibestream.media.mapper.EconomyTaskMapper;
import com.vibestream.media.mapper.EconomyTaskMapper.Task;
import com.vibestream.media.mapper.UploadMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Component
@RequiredArgsConstructor
public class EconomyVideoWorker {
    @org.springframework.beans.factory.annotation.Value("${vibestream.jobs.media-enabled:true}")
    private boolean mediaJobsEnabled = true;
    private final EconomyTaskMapper jobs;
    private final UploadMapper files;
    private final S3Client storage;
    private final SubmittedVideoProcessor processor;
    private final VideoProbe probe;
    private final TransactionTemplate transactions;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean();

    @Scheduled(fixedDelay=3000)
    public void scan() {
        if (!mediaJobsEnabled) return;
        if (busy.compareAndSet(false, true)) {
            worker.execute(() -> {
                try { runOne(); }
                catch (RuntimeException error) { log.warn("省流任务调度失败", error); }
                finally { busy.set(false); }
            });
        }
    }

    void runOne() {
        Task job = transactions.execute(tx -> {
            Task next = jobs.next();
            if (next == null) return null;
            if (next.attempts() >= 3) {
                jobs.finish(next.videoId(), next.attempts(), "FAILED", null);
                return null;
            }
            jobs.claim(next.videoId());
            return new Task(next.videoId(), next.attempts() + 1);
        });
        if (job == null) return;
        try {
            process(job);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (Exception error) {
            log.warn("省流转码失败 videoId={} attempt={}", job.videoId(), job.attempts(), error);
            jobs.finish(job.videoId(), job.attempts(), job.attempts() < 3 ? "QUEUED" : "FAILED", null);
        }
    }

    private void process(Task job) throws IOException, InterruptedException {
        var source = jobs.source(job.videoId());
        if (source == null) {
            jobs.finish(job.videoId(), job.attempts(), "SKIPPED", null);
            return;
        }
        Path input = Files.createTempFile("vibestream-master-", ".mp4");
        try {
            try (var stream = storage.getObject(r -> r.bucket(source.bucket()).key(source.objectKey())
                    .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(45))))) {
                Long length = stream.response().contentLength();
                if (length == null || length != source.sizeBytes() || length > 100L * 1024 * 1024) {
                    stream.abort();
                    throw new IOException("正式原片大小异常");
                }
                try (var out = Files.newOutputStream(input)) {
                    if (stream.transferTo(out) != length) throw new IOException("正式原片下载不完整");
                }
            }
            var result = processor.makeEconomyCopy(input,
                    new VideoProbe.Info(source.durationMs(), source.width(), source.height()));
            if (result.isEmpty()) {
                jobs.finish(job.videoId(), job.attempts(), "SKIPPED", null);
                return;
            }
            Path output = result.get();
            try {
                var info = probe.inspect(output);
                long size = Files.size(output);
                var file = new UploadMapper.Upload(source.owner(), source.bucket(),
                        "uploads/videos/" + source.owner() + "/" + UUID.randomUUID() + ".mp4", "480p.mp4");
                files.reserve(file);
                storage.putObject(r -> r.bucket(source.bucket()).key(file.getKey()).contentType("video/mp4")
                        .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(45))), RequestBody.fromFile(output));
                transactions.executeWithoutResult(tx -> {
                    if (!Integer.valueOf(0).equals(jobs.lockVideo(job.videoId()))) {
                        jobs.finish(job.videoId(), job.attempts(), "SKIPPED", null);
                        return;
                    }
                    // 失去执行权的产物留在待清理状态，由已有媒体回收任务处理。
                    if (jobs.finish(job.videoId(), job.attempts(), "READY", file.getId()) == 0) return;
                    if (files.ready(file.getId(), size, info.durationMs(), info.width(), info.height()) != 1
                            || files.associate(file.getId()) != 1) throw new IllegalStateException("省流文件关联失败");
                });
            } finally { Files.deleteIfExists(output); }
        } finally { Files.deleteIfExists(input); }
    }

    @PreDestroy
    public void stop() { worker.shutdownNow(); }
}
