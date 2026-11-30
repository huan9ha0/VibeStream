package com.vibestream.media.service;

import com.vibestream.media.mapper.VideoUploadTaskMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 上传任务状态分布指标。
 *
 * <p>队列深度用定时采样（一次 GROUP BY），而不是每次请求都查数据库。
 * 关注 QUEUED 持续增长（处理跟不上）与 PROCESSING 长期不降（worker 卡死）。
 */
@Component
public class UploadQueueGauge {

    private static final String[] STATUSES = {
            "UPLOADING", "QUEUED", "PROCESSING", "READY", "PUBLISHED", "FAILED", "EXPIRED", "CANCELLED"
    };

    private final VideoUploadTaskMapper tasks;
    private final Map<String, AtomicLong> depth = new LinkedHashMap<>();

    public UploadQueueGauge(VideoUploadTaskMapper tasks, MeterRegistry registry) {
        this.tasks = tasks;
        for (String status : STATUSES) {
            AtomicLong value = new AtomicLong();
            depth.put(status, value);
            Gauge.builder("vibestream.upload.tasks", value, AtomicLong::doubleValue)
                    .description("各状态的上传任务数量")
                    .tag("status", status)
                    .register(registry);
        }
    }

    @Scheduled(fixedDelayString = "${vibestream.upload.metrics-interval-millis:30000}",
            initialDelayString = "${vibestream.upload.metrics-interval-millis:30000}")
    public void sample() {
        try {
            for (var entry : tasks.countByStatus().entrySet()) {
                AtomicLong target = depth.get(entry.getKey());
                if (target != null && entry.getValue() != null) {
                    target.set(entry.getValue());
                }
            }
        } catch (RuntimeException ignored) {
            // 采样失败保持上次值，不影响业务。
        }
    }
}
