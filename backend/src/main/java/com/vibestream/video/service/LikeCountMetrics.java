package com.vibestream.video.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * 汇总健康度指标。真正判断「汇总是否落后」要看 oldestOverdueMs，而不是队列长度：
 * 队列长度约等于「近期被点赞的视频数」，本身有上界，不代表积压。
 */
@Component
public class LikeCountMetrics {

    private final LikeDirtyQueue queue;
    private final Counter repaired;

    public LikeCountMetrics(LikeDirtyQueue queue, MeterRegistry registry) {
        this.queue = queue;
        this.repaired = Counter.builder("vibestream.likes.count.repaired")
                .description("对账兜底修复的漏网视频数")
                .register(registry);
        Gauge.builder("vibestream.likes.count.pending", queue, LikeDirtyQueue::pendingSize)
                .description("待汇总视频数（≈近期活跃视频数，有上界）")
                .register(registry);
        Gauge.builder("vibestream.likes.count.processing", queue, LikeDirtyQueue::processingSize)
                .description("处理中视频数；持续增长说明有 worker 卡死")
                .register(registry);
        Gauge.builder("vibestream.likes.count.oldest.overdue", queue, LikeDirtyQueue::overdueMillis)
                .description("最早到期项的超期毫秒数；持续 > 0 说明汇总落后")
                .register(registry);
    }

    public void addRepaired(int count) {
        if (count > 0) {
            repaired.increment(count);
        }
    }
}
