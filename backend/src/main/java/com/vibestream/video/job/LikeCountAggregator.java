package com.vibestream.video.job;

import com.vibestream.video.service.LikeDirtyQueue;
import com.vibestream.video.service.VideoLikeCountService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 计数汇总 worker：每个线程「原子领取已到期的视频 → 汇总 → 释放租约」。
 *
 * <p>用延迟队列而不是定时全表扫描：
 * <ul>
 *   <li>吞吐不再被「每轮固定 N 个」写死；</li>
 *   <li>空闲时只有一次 Redis 队首查询，零数据库查询；</li>
 *   <li>多线程/多实例通过领取脚本互斥，不会重复汇总同一视频。</li>
 * </ul>
 *
 * <p>租约保证崩溃可恢复：领取时成员被移入 processing 并写入截止时间，
 * 汇总成功后释放；若进程中途退出，看门狗会把过期租约放回待汇总。
 */
@Slf4j
@Component
public class LikeCountAggregator {

    private final LikeDirtyQueue queue;
    private final VideoLikeCountService countService;
    private final int workers;
    private final int batch;
    private final long maxIdleMillis;
    private final int requeueBatch;

    private final AtomicBoolean running = new AtomicBoolean();
    private final List<Thread> threads = new ArrayList<>();

    public LikeCountAggregator(
            LikeDirtyQueue queue,
            VideoLikeCountService countService,
            @Value("${vibestream.video.like.aggregate-workers:4}") int workers,
            @Value("${vibestream.video.like.aggregate-batch:20}") int batch,
            @Value("${vibestream.video.like.aggregate-max-idle-millis:200}") long maxIdleMillis,
            @Value("${vibestream.video.like.aggregate-requeue-batch:500}") int requeueBatch) {
        this.queue = queue;
        this.countService = countService;
        this.workers = Math.max(1, workers);
        this.batch = Math.max(1, batch);
        this.maxIdleMillis = Math.max(50, maxIdleMillis);
        this.requeueBatch = Math.max(1, requeueBatch);
    }

    @PostConstruct
    void start() {
        running.set(true);
        for (int i = 0; i < workers; i++) {
            var thread = new Thread(this::loop, "like-count-" + i);
            thread.setDaemon(true);
            thread.start();
            threads.add(thread);
        }
        log.info("计数汇总 worker 已启动：workers={}，batch={}", workers, batch);
    }

    private void loop() {
        while (running.get()) {
            try {
                processOnce();
            } catch (RuntimeException failure) {
                log.warn("计数汇总循环异常，稍后重试", failure);
                sleep(500);
            }
        }
    }

    /** 单轮：领取一批并汇总；没有到期项时按下一个到期时间休眠。 */
    void processOnce() {
        List<Long> videoIds = queue.claimDue(batch);
        if (videoIds.isEmpty()) {
            sleep(queue.millisUntilNextDue(maxIdleMillis));
            return;
        }
        for (Long videoId : videoIds) {
            try {
                countService.refreshCount(videoId);
                // 成功后释放租约；失败则保留租约，等看门狗放回重试。
                queue.complete(videoId);
            } catch (RuntimeException failure) {
                log.warn("计数汇总失败，等待租约到期重试：videoId={}", videoId, failure);
            }
        }
    }

    /**
     * 看门狗：把租约过期的成员放回待汇总。
     * 覆盖「worker 在汇总完成前崩溃 / 发布重启 / 卡死」的场景。
     */
    @Scheduled(fixedDelayString = "${vibestream.video.like.aggregate-requeue-interval-millis:10000}")
    public void requeueExpired() {
        try {
            int requeued = queue.requeueExpired(requeueBatch);
            if (requeued > 0) {
                log.warn("回收过期租约：{} 个视频重新进入待汇总", requeued);
            }
        } catch (RuntimeException failure) {
            log.warn("回收过期租约失败", failure);
        }
    }

    private void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(Math.min(millis, maxIdleMillis));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running.set(false);
        }
    }

    @PreDestroy
    void stop() {
        running.set(false);
        threads.forEach(Thread::interrupt);
        for (Thread thread : threads) {
            try {
                thread.join(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
