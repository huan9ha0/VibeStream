package com.vibestream.video.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 背压开关：排空时间判据、连续性要求、回差。 */
class LikeBackpressureGateTest {

    private static final ConsumerLagSource NO_SAMPLE = () -> new ConsumerLagSource.Sample(0, 0);

    private LikeBackpressureGate gate(int enter, int exit, int consecutive) {
        return new LikeBackpressureGate(NO_SAMPLE, new SimpleMeterRegistry(),
                true, enter, exit, consecutive, 2_000_000);
    }

    @Test
    void consumerStalledTurnsOnSheddingEvenWithSmallLag() {
        var gate = gate(120, 30, 3);
        // 速率 0 且 lag > 0 → 排空时间无穷大：几千条积压就足够触发。
        for (int i = 0; i < 3; i++) {
            gate.evaluate(5_000, 0);
        }
        assertTrue(gate.shedding());
    }

    @Test
    void requiresConsecutiveSamples() {
        var gate = gate(120, 30, 3);
        gate.evaluate(5_000, 0);
        gate.evaluate(5_000, 0);
        assertFalse(gate.shedding(), "只超限两次不应触发");

        gate.evaluate(1_000, 2_000);   // 中间恢复正常 → 计数清零
        gate.evaluate(5_000, 0);
        gate.evaluate(5_000, 0);
        assertFalse(gate.shedding(), "中断后重新计数，仍未达到连续三次");
    }

    @Test
    void healthyBacklogDoesNotShed() {
        var gate = gate(120, 30, 3);
        // 实测 6000 RPS 时 lag ~1700、消费 ~5300/s → 0.3 秒，远低于阈值。
        for (int i = 0; i < 10; i++) {
            gate.evaluate(1_700, 5_300);
        }
        assertFalse(gate.shedding());
    }

    @Test
    void hysteresisKeepsSheddingUntilDrainedWell() {
        var gate = gate(120, 30, 1);
        gate.evaluate(500_000, 1_000);      // 500 秒排空 → 关闸
        assertTrue(gate.shedding());

        gate.evaluate(200_000, 1_000);      // 200 秒：高于退出阈值，继续关闸
        assertTrue(gate.shedding());

        gate.evaluate(20_000, 1_000);       // 20 秒 < 30 秒 → 开闸
        assertFalse(gate.shedding());
    }

    @Test
    void hardLagLimitShedsEvenWhenRateLooksHealthy() {
        var gate = gate(120, 30, 1);
        gate.evaluate(3_000_000, 100_000);  // 排空 30 秒，但绝对积压过大
        assertTrue(gate.shedding());
    }
}
