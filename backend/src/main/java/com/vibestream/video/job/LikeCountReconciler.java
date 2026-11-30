package com.vibestream.video.job;

import com.vibestream.video.mapper.videolikecount.VideoLikeCountBucketMapper;
import com.vibestream.video.service.LikeCountMetrics;
import com.vibestream.video.service.LikeDirtyQueue;
import com.vibestream.video.service.VideoLikeCountService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 计数对账（兜底）：修复「事件根本没进 Redis」的漏网视频。
 *
 * <p>与第 1 层（租约）的区别：
 * <ul>
 *   <li>租约覆盖「领取后崩溃」，恢复时间 ≤ 40 秒，纯 Redis；</li>
 *   <li>本对账覆盖「标记失败 / Redis 丢数据」，是灾备，所以频率很低。</li>
 * </ul>
 *
 * <p>关键：汇总前先确认该视频不在 pending / processing 中。否则会把「正在等 2 秒去抖」
 * 的正常任务提前汇总，破坏去抖、把热点视频的汇总频率重新拉高。
 */
@Slf4j
@Component
public class LikeCountReconciler {

    private final VideoLikeCountBucketMapper bucketMapper;
    private final LikeDirtyQueue queue;
    private final VideoLikeCountService countService;
    private final LikeCountMetrics metrics;
    private final int batch;
    private final long budgetMillis;

    /** 仅由调度线程读写，用于分页推进。 */
    private long afterVideoId = 0L;

    public LikeCountReconciler(
            VideoLikeCountBucketMapper bucketMapper,
            LikeDirtyQueue queue,
            VideoLikeCountService countService,
            LikeCountMetrics metrics,
            @Value("${vibestream.video.like.reconcile-batch:200}") int batch,
            @Value("${vibestream.video.like.reconcile-budget-millis:2000}") long budgetMillis) {
        this.bucketMapper = bucketMapper;
        this.queue = queue;
        this.countService = countService;
        this.metrics = metrics;
        this.batch = Math.max(1, batch);
        this.budgetMillis = Math.max(100, budgetMillis);
    }

    /**
     * 低频对账。启动后先跑一次（发布重启后 Redis 里可能有残留，也可能有丢失），
     * 之后按固定间隔继续。单轮有时间预算，超时留到下一轮，避免阻塞其他定时任务。
     */
    @Scheduled(fixedDelayString = "${vibestream.video.like.reconcile-interval-millis:600000}",
            initialDelayString = "${vibestream.video.like.reconcile-initial-delay-millis:60000}")
    public void reconcile() {
        long deadline = System.nanoTime() + budgetMillis * 1_000_000L;
        int repaired = 0;
        int scanned = 0;
        try {
            while (System.nanoTime() < deadline) {
                List<Long> candidates = bucketMapper.selectDirtyVideoIds(afterVideoId);
                if (candidates.isEmpty()) {
                    afterVideoId = 0L;      // 扫到末尾，下轮从头开始
                    break;
                }
                scanned += candidates.size();
                afterVideoId = candidates.get(candidates.size() - 1);

                var missing = queue.missingFromQueues(candidates);
                for (Long videoId : missing) {
                    try {
                        countService.refreshCount(videoId);
                        repaired++;
                    } catch (RuntimeException failure) {
                        log.warn("对账修复失败，下一轮重试：videoId={}", videoId, failure);
                    }
                    if (System.nanoTime() >= deadline) {
                        break;
                    }
                }
            }
        } catch (RuntimeException failure) {
            log.warn("计数对账中断，下一轮继续", failure);
        } finally {
            metrics.addRepaired(repaired);
            if (repaired > 0) {
                log.warn("计数对账修复了 {} 个漏网视频（本轮扫描 {} 个脏视频）", repaired, scanned);
            }
        }
    }
}
