package com.vibestream.video.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 事务提交后把「需要汇总的视频」放入延迟队列。
 *
 * <p>必须等提交后再标记：若在事务内标记，worker 可能在提交前领取并读到旧增量，
 * 随后清零，导致这次增量永远丢失。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LikeDirtyNotifier {

    private final LikeDirtyQueue queue;
    private final AtomicLong nextLogAt = new AtomicLong();

    public void afterCommit(Collection<Long> videoIds) {
        if (videoIds.isEmpty()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("计数汇总标记必须在事务中注册");
        }
        var snapshot = List.copyOf(videoIds);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                markSafely(snapshot);
            }
        });
    }

    private void markSafely(List<Long> videoIds) {
        try {
            videoIds.forEach(queue::markDirty);
        } catch (RuntimeException failure) {
            // 事务已提交，标记失败不能回滚业务；dirty 标记仍在，兜底扫描会补。
            long now = System.currentTimeMillis();
            long next = nextLogAt.get();
            if (now >= next && nextLogAt.compareAndSet(next, now + 60_000)) {
                log.warn("计数汇总标记失败，等待兜底扫描：videos={}", videoIds.size(), failure);
            }
        }
    }
}
