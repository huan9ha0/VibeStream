package com.vibestream.video;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.common.exception.RateLimitedException;
import com.vibestream.common.id.VersionGenerator;
import com.vibestream.video.mq.VideoLikeCommand;
import com.vibestream.video.mq.VideoLikeProducer;
import com.vibestream.video.service.ConsumerLagSource;
import com.vibestream.video.service.LikeBackpressureGate;
import com.vibestream.video.service.VideoLikeRateLimiter;
import com.vibestream.video.service.VideoLikeService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class VideoLikeVersionBindingTest {
    private static final String ID = "12345678-1234-4234-8234-123456789abc";

    private static VideoLikeRateLimiter generousLimiter() {
        return new VideoLikeRateLimiter(1000, 1000);
    }

    /** 背压在其余用例里保持关闭状态（enabled=false）。 */
    private static LikeBackpressureGate openGate() {
        return new LikeBackpressureGate(() -> new ConsumerLagSource.Sample(0, 0),
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry(),
                false, 120, 30, 3, 2_000_000);
    }

    @Test
    @SuppressWarnings("unchecked")
    void producerReceivesRedisVersionWithoutLosingLongPrecision() {
        var redis = mock(StringRedisTemplate.class);
        var generator = mock(VersionGenerator.class);
        var producer = mock(VideoLikeProducer.class);
        when(generator.nextId()).thenReturn(2000000000000000000L);
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any()))
                .thenReturn("7:3:true:2000000000000000001");
        when(producer.send(any())).thenReturn(CompletableFuture.completedFuture(null));
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::getLoginIdAsLong).thenReturn(7L);
            var service = new VideoLikeService(producer, redis, generator, generousLimiter(), openGate());
            assertEquals("ACCEPTED", service.submit(3L, ID, true).join().status());
        }
        var command = ArgumentCaptor.forClass(VideoLikeCommand.class);
        verify(producer).send(command.capture());
        assertEquals(2000000000000000001L, command.getValue().version());
        // ARGV: 绑定前缀、雪花种子、绑定 TTL（秒）。
        verify(redis).execute(any(RedisScript.class),
                eq(List.of("vibestream:like:version:" + ID, "vibestream:like:version-sequence")),
                eq("7:3:true:"), eq("2000000000000000000"), eq("300"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void reusedOperationWithDifferentTargetIsRejectedBeforeKafka() {
        var redis = mock(StringRedisTemplate.class);
        var producer = mock(VideoLikeProducer.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any()))
                .thenReturn("7:3:true:2000000000000000001");
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::getLoginIdAsLong).thenReturn(7L);
            var service = new VideoLikeService(
                    producer, redis, mock(VersionGenerator.class), generousLimiter(), openGate());
            assertThrows(InvalidArgumentException.class, () -> service.submit(3L, ID, false));
        }
        verifyNoInteractions(producer);
    }

    @Test
    void rateLimitedRequestNeverTouchesRedisOrKafka() {
        var redis = mock(StringRedisTemplate.class);
        var producer = mock(VideoLikeProducer.class);
        // 速率 1/秒、突发 1：第二次请求必然被拒。
        var limiter = new VideoLikeRateLimiter(1, 1);
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::getLoginIdAsLong).thenReturn(9L);
            var service = new VideoLikeService(
                    producer, redis, mock(VersionGenerator.class), limiter, openGate());
            StpUtil.getLoginIdAsLong();
            // 第一次会走到 Redis（未配置返回值 → 抛异常），只关心第二次被限流拦下。
            assertThrows(Exception.class, () -> service.submit(3L, ID, true));
            assertThrows(RateLimitedException.class, () -> service.submit(3L, ID, true));
        }
        verifyNoInteractions(producer);
    }
}
