package com.vibestream.video.service;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 写入背压开关。
 *
 * <p>为什么需要：接口只要 Kafka 收下就返回 202，但它看不到消费者是否跟得上。
 * 消费者一旦停滞（MySQL 抖动、再均衡、GC），积压会无限增长，最终越过保留期被删除，
 * 表现为「接口一直成功，数据却丢了」。
 *
 * <p>判据不是 lag 条数，而是「排空时间 = lag ÷ 消费速率」：消费停摆时速率为 0，
 * 排空时间立刻变成无穷大，因此少量积压就能识别，不需要等积压涨到百万级。
 *
 * <p>进入/退出阈值不同（回差），并要求连续多次超限，避免正常抖动导致反复开关。
 */
@Slf4j
@Component
public class LikeBackpressureGate {

    private final ConsumerLagSource probe;
    private final boolean enabled;
    private final int enterDrainSeconds;
    private final int exitDrainSeconds;
    private final int consecutiveSamples;
    private final long hardLagLimit;

    private volatile boolean shedding;
    private int overLimitStreak;

    public LikeBackpressureGate(
            ConsumerLagSource probe,
            MeterRegistry registry,
            @Value("${vibestream.video.like.backpressure.enabled:true}") boolean enabled,
            @Value("${vibestream.video.like.backpressure.enter-drain-seconds:120}") int enterDrainSeconds,
            @Value("${vibestream.video.like.backpressure.exit-drain-seconds:30}") int exitDrainSeconds,
            @Value("${vibestream.video.like.backpressure.consecutive-samples:3}") int consecutiveSamples,
            @Value("${vibestream.video.like.backpressure.hard-lag-limit:2000000}") long hardLagLimit) {
        this.probe = probe;
        this.enabled = enabled;
        this.enterDrainSeconds = Math.max(1, enterDrainSeconds);
        this.exitDrainSeconds = Math.max(1, exitDrainSeconds);
        this.consecutiveSamples = Math.max(1, consecutiveSamples);
        this.hardLagLimit = Math.max(1, hardLagLimit);
        Gauge.builder("vibestream.likes.write.shedding", this, gate -> gate.shedding ? 1 : 0)
                .description("1 = 正在拒绝点赞写入（背压生效）")
                .register(registry);
    }

    /** 请求路径只读这个布尔值，无 IO。 */
    public boolean shedding() {
        return enabled && shedding;
    }

    @Scheduled(fixedDelayString = "${vibestream.video.like.backpressure.sample-interval-millis:5000}")
    public void sample() {
        if (!enabled) {
            return;
        }
        var sample = probe.sample();
        if (sample.lag() < 0) {
            return;                       // 采样失败：保持现状
        }
        evaluate(sample.lag(), sample.ratePerSecond());
    }

    /** 状态机，包可见以便单测。 */
    void evaluate(long lag, double ratePerSecond) {
        double drainSeconds = ratePerSecond <= 0
                ? (lag > 0 ? Double.MAX_VALUE : 0)
                : lag / ratePerSecond;

        if (shedding) {
            if (drainSeconds < exitDrainSeconds) {
                shedding = false;
                overLimitStreak = 0;
                log.warn("背压解除：积压已排空到 {} 秒以内，恢复接单", exitDrainSeconds);
            }
            return;
        }

        boolean overLimit = drainSeconds > enterDrainSeconds || lag > hardLagLimit;
        if (!overLimit) {
            overLimitStreak = 0;
            return;
        }
        overLimitStreak++;
        if (overLimitStreak >= consecutiveSamples) {
            shedding = true;
            log.error("背压生效：lag={}，消费速率={}/s，预计排空={}秒，暂停接收点赞写入",
                    lag, String.format("%.0f", ratePerSecond),
                    drainSeconds == Double.MAX_VALUE ? "∞" : String.format("%.0f", drainSeconds));
        }
    }
}
