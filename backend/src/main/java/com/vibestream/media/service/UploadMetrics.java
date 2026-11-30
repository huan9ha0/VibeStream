package com.vibestream.media.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 上传链路的打点入口：处理耗时与失败原因。
 *
 * <p>只依赖 MeterRegistry，不依赖任何 mapper，业务类注入它不会引入额外耦合。
 * 队列深度由 {@link UploadQueueGauge} 单独采样。
 */
@Component
public class UploadMetrics {

    private final MeterRegistry registry;
    private final Timer processing;
    private final Map<String, Counter> failures = new ConcurrentHashMap<>();

    public UploadMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.processing = Timer.builder("vibestream.upload.processing")
                .description("后台处理单个投稿的耗时")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);
    }

    public void recordProcessing(Duration duration) {
        processing.record(duration);
    }

    public void recordFailure(String code) {
        failures.computeIfAbsent(code == null ? "unknown" : code, key ->
                Counter.builder("vibestream.upload.failures")
                        .description("投稿处理失败次数，按错误码区分")
                        .tag("code", key)
                        .register(registry)).increment();
    }
}
