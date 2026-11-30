package com.vibestream.comment.cache;

import org.junit.jupiter.api.Test;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class HotCommentRedisGateTest {
    @Test
    void cooldownAllowsOnlyOneProbeAndIgnoresLateSuccess() {
        var clock = new AtomicLong();
        var gate = new HotCommentRedisGate(5_000, clock::get);
        var first = gate.acquire();
        assertSame(first, gate.acquire());
        gate.failed(first);
        gate.completed(first);
        assertNull(gate.acquire());
        clock.set(TimeUnit.SECONDS.toNanos(5));
        var probe = gate.acquire();
        assertNotNull(probe);
        assertNull(gate.acquire());
        gate.completed(first);
        assertNull(gate.acquire());
        gate.completed(probe);
        assertNotNull(gate.acquire());
    }

    @Test
    void failedProbeStartsAnotherCooldownAndCannotBeClearedByCompletion() {
        var clock = new AtomicLong();
        var gate = new HotCommentRedisGate(5_000, clock::get);
        gate.failed(gate.acquire());
        clock.set(TimeUnit.SECONDS.toNanos(5));
        var probe = gate.acquire();
        gate.failed(probe);
        gate.completed(probe);
        clock.set(TimeUnit.SECONDS.toNanos(9));
        assertNull(gate.acquire());
        clock.set(TimeUnit.SECONDS.toNanos(10));
        assertNotNull(gate.acquire());
    }
}
