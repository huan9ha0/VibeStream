package com.vibestream.comment.cache;

import com.vibestream.comment.service.CommentException;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.Semaphore;

@Slf4j
@Service
public class HotCommentCacheService {

    private final HotCommentCacheStore store;
    private final HotCommentLoader loader;
    private final RedissonClient redisson;
    private final Semaphore loadPermits;

    public HotCommentCacheService(HotCommentCacheStore store, HotCommentLoader loader,
                                 RedissonClient redisson, HotCommentCacheProperties properties) {
        this.store = store;
        this.loader = loader;
        this.redisson = redisson;
        this.loadPermits = new Semaphore(properties.getMaxConcurrentLoads());
    }

    public HotCommentCacheEntry get(long videoId) {
        var cached = store.get(videoId);
        if (cached != null) {
            return cached;
        }

        RLock lock = redisson.getLock(
                "comments:hot:first:v1:" + videoId + ":rebuild-lock"
        );

        boolean acquired;
        try {
            acquired = lock.tryLock(300, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw CommentException.busy();
        }

        if (!acquired) {
            // 等待期间，其他请求可能刚刚完成重建。
            cached = store.get(videoId);
            if (cached != null) {
                return cached;
            }
            throw CommentException.busy();
        }

        try {
            // 获锁后再次检查，避免重复查库。
            cached = store.get(videoId);
            if (cached != null) {
                return cached;
            }

            String token = store.beginRebuild(videoId);

            var loaded = loadFromDatabase(videoId);

            if (!store.putIfCurrent(videoId, token, loaded)) {
                throw CommentException.busy();
            }

            return loaded;
        } finally {
            release(lock, videoId);
        }
    }

    private HotCommentCacheEntry loadFromDatabase(long videoId) {
        // 每实例限制热评回源并发，不排队；异常时也必须归还许可。
        if (!loadPermits.tryAcquire()) {
            throw CommentException.busy();
        }
        try {
            return loader.load(videoId);
        } finally {
            loadPermits.release();
        }
    }

    private void release(RLock lock, long videoId) {
        try {
            lock.unlock();
        } catch (RuntimeException e) {
            // 解锁失败不能覆盖原来的查询异常或结果。
            log.warn("释放热评重建锁失败，videoId={}", videoId, e);
        }
    }
}
