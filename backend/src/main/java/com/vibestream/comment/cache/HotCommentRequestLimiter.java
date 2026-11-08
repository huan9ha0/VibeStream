package com.vibestream.comment.cache;

import java.util.function.LongSupplier;

/** 每实例令牌桶：限制持续速率，同时允许至多一桶的突发请求。 */
final class HotCommentRequestLimiter {
    private final int capacity;
    private final LongSupplier clock;
    private double tokens;
    private long lastRefillNanos;

    HotCommentRequestLimiter(int requestsPerSecond) {
        this(requestsPerSecond, System::nanoTime);
    }

    HotCommentRequestLimiter(int requestsPerSecond, LongSupplier clock) {
        if (requestsPerSecond < 1) throw new IllegalArgumentException("限流速率必须大于零");
        this.capacity = requestsPerSecond;
        this.clock = clock;
        this.tokens = requestsPerSecond;
        this.lastRefillNanos = clock.getAsLong();
    }

    synchronized boolean tryAcquire() {
        long now = clock.getAsLong();
        long elapsed = now - lastRefillNanos;
        tokens = Math.min(capacity, tokens + elapsed / 1_000_000_000.0 * capacity);
        lastRefillNanos = now;
        if (tokens < 1) return false;
        tokens -= 1;
        return true;
    }
}
