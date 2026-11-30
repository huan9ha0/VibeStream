package com.vibestream.video.service;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 每用户令牌桶：突发可用、持续速率受限、用户之间互不影响。 */
class VideoLikeRateLimiterTest {

    private final AtomicLong clock = new AtomicLong();

    private VideoLikeRateLimiter limiter(int rate, int burst) {
        return new VideoLikeRateLimiter(rate, burst, clock::get);
    }

    @Test
    void allowsBurstThenRejects() {
        var limiter = limiter(2, 4);
        for (int i = 0; i < 4; i++) {
            assertTrue(limiter.tryAcquire(1L), "第 " + (i + 1) + " 次突发应通过");
        }
        assertFalse(limiter.tryAcquire(1L), "超过突发容量应被拒绝");
    }

    @Test
    void refillsAtConfiguredRate() {
        var limiter = limiter(2, 2);
        assertTrue(limiter.tryAcquire(1L));
        assertTrue(limiter.tryAcquire(1L));
        assertFalse(limiter.tryAcquire(1L));

        // 0.5 秒补 1 个令牌（速率 2/秒）。
        clock.addAndGet(500_000_000L);
        assertTrue(limiter.tryAcquire(1L));
        assertFalse(limiter.tryAcquire(1L));

        // 继续等 0.5 秒再补 1 个，但不会超过突发上限。
        clock.addAndGet(10_000_000_000L);
        assertTrue(limiter.tryAcquire(1L));
        assertTrue(limiter.tryAcquire(1L));
        assertFalse(limiter.tryAcquire(1L));
    }

    @Test
    void oneUserDoesNotAffectAnother() {
        var limiter = limiter(1, 1);
        assertTrue(limiter.tryAcquire(1L));
        assertFalse(limiter.tryAcquire(1L));
        assertTrue(limiter.tryAcquire(2L), "另一个用户应拥有独立令牌桶");
    }

    @Test
    void rejectsInvalidConfiguration() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new VideoLikeRateLimiter(0, 1, clock::get));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new VideoLikeRateLimiter(10, 5, clock::get));
    }
}
