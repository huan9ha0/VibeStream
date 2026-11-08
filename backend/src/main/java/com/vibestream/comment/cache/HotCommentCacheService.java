package com.vibestream.comment.cache;

import com.vibestream.comment.service.CommentException;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisConnectionException;
import org.redisson.client.RedisTimeoutException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

@Slf4j
@Service
public class HotCommentCacheService {
    private final HotCommentCacheStore store;
    private final HotCommentLoader loader;
    private final RedissonClient redisson;
    private final Semaphore loadPermits;
    private final HotCommentRequestLimiter requestLimiter;
    private final HotCommentRedisGate redisGate;
    private final long fallbackWaitMillis;
    private final ConcurrentHashMap<Long, CompletableFuture<HotCommentCacheEntry>> fallbackLoads =
            new ConcurrentHashMap<>();
    private final AtomicLong nextLogAt = new AtomicLong();

    public HotCommentCacheService(HotCommentCacheStore store, HotCommentLoader loader,
                                 RedissonClient redisson, HotCommentCacheProperties properties) {
        this.store = store;
        this.loader = loader;
        this.redisson = redisson;
        this.loadPermits = new Semaphore(properties.getMaxConcurrentLoads());
        this.requestLimiter = new HotCommentRequestLimiter(properties.getRequestsPerSecond());
        this.redisGate = new HotCommentRedisGate(properties.getRedisCooldownMillis());
        this.fallbackWaitMillis = properties.getFallbackWaitMillis();
    }

    public HotCommentCacheEntry get(long videoId) {
        if (!requestLimiter.tryAcquire()) throw CommentException.tooManyRequests();
        var attempt = redisGate.acquire();
        if (attempt == null) return loadWithoutRedis(videoId);
        try {
            return getWithRedis(videoId, attempt);
        } catch (RedisUnavailable e) {
            // 只有查库前的 Redis 故障到达这里，数据库异常不会进入此分支。
            return loadWithoutRedis(videoId);
        } finally {
            redisGate.completed(attempt);
        }
    }

    private HotCommentCacheEntry getWithRedis(long videoId, HotCommentRedisGate.Attempt attempt) {
        var cached = redisCall(() -> store.get(videoId), attempt);
        if (cached != null) return cached;

        RLock lock = redisson.getLock("comments:hot:first:v1:" + videoId + ":rebuild-lock");
        boolean acquired = redisCall(() -> {
            try {
                return lock.tryLock(300, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw CommentException.busy();
            }
        }, attempt);

        if (!acquired) {
            cached = redisCall(() -> store.get(videoId), attempt);
            if (cached != null) return cached;
            throw CommentException.busy();
        }

        try {
            cached = redisCall(() -> store.get(videoId), attempt);
            if (cached != null) return cached;
            String token = redisCall(() -> store.beginRebuild(videoId), attempt);
            var loaded = loadFromDatabase(videoId);
            try {
                if (!redisCall(() -> store.putIfCurrent(videoId, token, loaded), attempt)) {
                    // 编号失效是删除/过期导致的业务拒绝，不能降级绕过。
                    throw CommentException.busy();
                }
            } catch (RedisUnavailable e) {
                // 数据库已查完，写缓存故障只降级本次缓存写入，不重复查询。
                return loaded;
            }
            return loaded;
        } finally {
            release(lock, videoId, attempt);
        }
    }

    private <T> T redisCall(Supplier<T> action, HotCommentRedisGate.Attempt attempt) {
        try {
            return action.get();
        } catch (RuntimeException e) {
            if (!isRedisUnavailable(e)) throw e;
            redisGate.failed(attempt);
            warnLimited("Redis不可用，热评暂时降级为受限查库", e);
            throw new RedisUnavailable(e);
        }
    }

    private boolean isRedisUnavailable(Throwable error) {
        // 仅在 Redis 调用处判断。相同类型的数据库超时不会被捕获。
        for (int depth = 0; error != null && depth < 16; depth++, error = error.getCause()) {
            if (error instanceof RedisConnectionFailureException
                    || error instanceof QueryTimeoutException
                    || error instanceof RedisConnectionException
                    || error instanceof RedisTimeoutException) return true;
        }
        return false;
    }

    private HotCommentCacheEntry loadWithoutRedis(long videoId) {
        var mine = new CompletableFuture<HotCommentCacheEntry>();
        var existing = fallbackLoads.putIfAbsent(videoId, mine);
        if (existing != null) return await(existing);
        try {
            var result = loadFromDatabase(videoId);
            mine.complete(result);
            return result;
        } catch (RuntimeException | Error e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            // 仅合并进行中的请求，不保留本地旧数据或失败结果。
            fallbackLoads.remove(videoId, mine);
        }
    }

    private HotCommentCacheEntry await(CompletableFuture<HotCommentCacheEntry> result) {
        try {
            return result.get(fallbackWaitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw CommentException.busy();
        } catch (TimeoutException e) {
            // 等待者超时不取消其他请求共用的查询。
            throw CommentException.busy();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            if (e.getCause() instanceof Error cause) throw cause;
            throw new IllegalStateException("热评回源失败", e.getCause());
        }
    }

    private HotCommentCacheEntry loadFromDatabase(long videoId) {
        if (!loadPermits.tryAcquire()) throw CommentException.busy();
        try {
            return loader.load(videoId);
        } finally {
            loadPermits.release();
        }
    }

    private void release(RLock lock, long videoId, HotCommentRedisGate.Attempt attempt) {
        try {
            lock.unlock();
        } catch (RuntimeException e) {
            if (isRedisUnavailable(e)) redisGate.failed(attempt);
            // 释放失败不覆盖数据库异常或结果；Redisson 的租期负责最终释放。
            warnLimited("释放热评重建锁失败，videoId=" + videoId, e);
        }
    }

    private void warnLimited(String message, RuntimeException error) {
        long now = System.currentTimeMillis();
        long next = nextLogAt.get();
        if (now >= next && nextLogAt.compareAndSet(next, now + 60_000)) {
            log.warn(message, error);
        }
    }

    private static final class RedisUnavailable extends RuntimeException {
        RedisUnavailable(RuntimeException cause) {
            super(cause);
        }
    }
}
