package com.vibestream.comment.cache;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Component
@RequiredArgsConstructor
public class HotCommentCacheInvalidator {

    private final HotCommentCacheStore store;
    private final AtomicLong nextLogAt = new AtomicLong();

    public void afterCommit(long videoId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("缓存失效回调必须在事务中注册");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                invalidateSafely(videoId);
            }
        });
    }

    private void invalidateSafely(long videoId) {
        try {
            store.invalidate(videoId);
        } catch (RuntimeException e) {
            // 数据库已提交，缓存失败不能改变删除结果；每实例限频记录。
            long now = System.currentTimeMillis();
            long next = nextLogAt.get();
            if (now >= next && nextLogAt.compareAndSet(next, now + 60_000)) {
                log.warn("热评缓存失效失败，等待TTL过期，videoId={}", videoId, e);
            }
        }
    }
}
