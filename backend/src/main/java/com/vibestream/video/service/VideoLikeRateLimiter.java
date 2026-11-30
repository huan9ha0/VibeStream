package com.vibestream.video.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * 每用户令牌桶。operationId 由客户端提供，若不限制，单个客户端可不断换新 UUID
 * 让 Redis 里的版本绑定无限增长；限流把「绑定 key 的数量」按用户数封顶。
 *
 * <p>每个实例各自计数，所以两个实例的实际上限是配置值的两倍；点赞是用户主动动作，
 * 正常用户远低于阈值，这个偏差可以接受。
 */
@Component
public class VideoLikeRateLimiter {

    private final int capacity;
    private final double refillPerNano;
    private final LongSupplier clock;
    private final Cache<Long, Bucket> buckets;

    @Autowired
    public VideoLikeRateLimiter(
            @Value("${vibestream.video.like.requests-per-second:10}") int requestsPerSecond,
            @Value("${vibestream.video.like.burst-capacity:20}") int burstCapacity) {
        this(requestsPerSecond, burstCapacity, System::nanoTime);
    }

    /** 测试用：可注入时钟，使令牌恢复可控。 */
    VideoLikeRateLimiter(int requestsPerSecond, int burstCapacity, LongSupplier clock) {
        if (requestsPerSecond < 1) {
            throw new IllegalArgumentException("点赞限流速率必须大于零");
        }
        if (burstCapacity < requestsPerSecond) {
            throw new IllegalArgumentException("突发容量不能小于每秒速率");
        }
        this.capacity = burstCapacity;
        this.refillPerNano = requestsPerSecond / 1_000_000_000.0;
        this.clock = clock;
        // 空闲用户自动淘汰，避免按用户数无限占用内存。
        this.buckets = Caffeine.newBuilder()
                .maximumSize(200_000)
                .expireAfterAccess(Duration.ofMinutes(2))
                .build();
    }

    /** 取一个令牌；不足返回 false，由调用方映射为 429。 */
    public boolean tryAcquire(long userId) {
        var bucket = buckets.get(userId, ignored -> new Bucket(capacity, clock.getAsLong()));
        return bucket.tryAcquire(capacity, refillPerNano, clock.getAsLong());
    }

    private static final class Bucket {
        private double tokens;
        private long lastRefillNanos;

        Bucket(int initialTokens, long now) {
            this.tokens = initialTokens;
            this.lastRefillNanos = now;
        }

        synchronized boolean tryAcquire(int capacity, double refillPerNano, long now) {
            long elapsed = now - lastRefillNanos;
            if (elapsed > 0) {
                tokens = Math.min(capacity, tokens + elapsed * refillPerNano);
                lastRefillNanos = now;
            }
            if (tokens < 1) {
                return false;
            }
            tokens -= 1;
            return true;
        }
    }
}
