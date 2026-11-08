package com.vibestream.comment.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.ArrayList;
import static org.junit.jupiter.api.Assertions.*;

class HotCommentRequestLimiterTest {
    @Test
    void tokensRefillGraduallyAndIdleTimeCannotExceedCapacity() {
        var clock = new AtomicLong();
        var limiter = new HotCommentRequestLimiter(2, clock::get);
        assertTrue(limiter.tryAcquire());
        assertTrue(limiter.tryAcquire());
        assertFalse(limiter.tryAcquire());
        clock.set(TimeUnit.MILLISECONDS.toNanos(250));
        assertFalse(limiter.tryAcquire());
        clock.set(TimeUnit.MILLISECONDS.toNanos(500));
        assertTrue(limiter.tryAcquire());
        assertFalse(limiter.tryAcquire());
        clock.set(TimeUnit.SECONDS.toNanos(100));
        assertTrue(limiter.tryAcquire());
        assertTrue(limiter.tryAcquire());
        assertFalse(limiter.tryAcquire());
    }

    @Test
    @Timeout(5)
    void concurrentRequestsCannotSpendTheSameTokens() throws Exception {
        var limiter = new HotCommentRequestLimiter(20, () -> 0L);
        try (var workers = Executors.newFixedThreadPool(8)) {
            var results = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 100; i++) results.add(workers.submit(limiter::tryAcquire));
            int accepted = 0;
            for (var result : results) if (result.get()) accepted++;
            assertEquals(20, accepted);
        }
    }
}
