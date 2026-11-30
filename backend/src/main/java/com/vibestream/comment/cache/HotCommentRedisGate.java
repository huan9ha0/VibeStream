package com.vibestream.comment.cache;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** 每实例的故障冷却与单请求恢复探测，不持有数据库连接。 */
final class HotCommentRedisGate {
    private enum Mode { HEALTHY, COOLDOWN, PROBE }
    record Attempt(Mode mode, long retryAt) {}

    private final long cooldownNanos;
    private final LongSupplier clock;
    private Attempt current = new Attempt(Mode.HEALTHY, 0);

    HotCommentRedisGate(long cooldownMillis) {
        this(cooldownMillis, System::nanoTime);
    }

    HotCommentRedisGate(long cooldownMillis, LongSupplier clock) {
        this.cooldownNanos = TimeUnit.MILLISECONDS.toNanos(cooldownMillis);
        this.clock = clock;
    }

    synchronized Attempt acquire() {
        if (current.mode() == Mode.HEALTHY) return current;
        if (current.mode() == Mode.PROBE || clock.getAsLong() - current.retryAt() < 0) return null;
        current = new Attempt(Mode.PROBE, 0);
        return current;
    }

    synchronized void failed(Attempt attempt) {
        if (current == attempt) {
            current = new Attempt(Mode.COOLDOWN, clock.getAsLong() + cooldownNanos);
        }
    }

    synchronized void completed(Attempt attempt) {
        // 迟到的成功不能覆盖其他请求已经发现的故障。
        if (current == attempt && current.mode() == Mode.PROBE) {
            current = new Attempt(Mode.HEALTHY, 0);
        }
    }
}
