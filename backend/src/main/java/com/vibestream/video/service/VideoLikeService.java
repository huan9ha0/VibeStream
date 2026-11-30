package com.vibestream.video.service;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.common.exception.RateLimitedException;
import com.vibestream.common.exception.ServiceBusyException;
import com.vibestream.common.id.VersionGenerator;
import com.vibestream.video.dto.VideoLikeResponse;
import com.vibestream.video.mq.VideoLikeCommand;
import com.vibestream.video.mq.VideoLikeProducer;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@Service
@RequiredArgsConstructor
public class VideoLikeService {

    private final VideoLikeProducer videoLikeProducer;
    private final StringRedisTemplate redisTemplate;

    private static final DefaultRedisScript<String> BIND_VERSION = new DefaultRedisScript<>();
    static {
        BIND_VERSION.setLocation(new org.springframework.core.io.ClassPathResource("redis/bind-like-version.lua"));
        BIND_VERSION.setResultType(String.class);
    }
    private final VersionGenerator versionGenerator;
    private final VideoLikeRateLimiter rateLimiter;
    private final LikeBackpressureGate backpressure;

    /** 客户端重试窗口：绑定 key 的存活时间，同时也是「重试仍算同一动作」的上限。 */
    @Value("${vibestream.video.like.binding-ttl-seconds:300}")
    private long bindingTtlSeconds = 300;

    public CompletableFuture<VideoLikeResponse> submit(
            Long videoId,
            String operationId,
            boolean liked
    ) {
        Long userId = StpUtil.getLoginIdAsLong();

        if (videoId == null || videoId <= 0) {
            throw new InvalidArgumentException("视频ID必须大于0");
        }

        // 系统级背压优先：消费跟不上时直接拒绝，不消耗用户令牌也不占 Redis。
        if (backpressure.shedding()) {
            throw new ServiceBusyException("点赞服务繁忙，请稍后重试");
        }

        // 先限流，避免无效请求消耗 Redis 的版本绑定空间。
        if (!rateLimiter.tryAcquire(userId)) {
            throw new RateLimitedException("操作过于频繁，请稍后重试");
        }

        String normalizedOperationId =
                normalizeOperationId(operationId);

        long version = getOrCreateVersion(
                userId,
                videoId,
                normalizedOperationId,
                liked
        );

        VideoLikeCommand command = new VideoLikeCommand(
                normalizedOperationId,
                userId,
                videoId,
                liked,
                version
        );

        return videoLikeProducer.send(command)
                .thenApply(result -> new VideoLikeResponse(
                        normalizedOperationId,
                        "ACCEPTED"
                ));
    }

    private String normalizeOperationId(String operationId) {
        if (operationId == null || operationId.length() != 36) {
            throw new InvalidArgumentException("操作编号必须是UUID");
        }

        try {
            return UUID.fromString(operationId).toString();
        } catch (IllegalArgumentException exception) {
            throw new InvalidArgumentException("操作编号必须是UUID");
        }
    }

    private long getOrCreateVersion(
            Long userId,
            Long videoId,
            String operationId,
            boolean liked
    ) {
        String key = "vibestream:like:version:" + operationId;
        String binding = userId + ":" + videoId + ":" + liked + ":";
        String candidate = Long.toString(versionGenerator.nextId());

        String stored = redisTemplate.execute(
                BIND_VERSION,
                List.of(key, "vibestream:like:version-sequence"),
                binding, candidate, Long.toString(bindingTtlSeconds)
        );

        if (stored == null) {
            throw new IllegalStateException("获取操作版本失败");
        }

        if (!stored.startsWith(binding)) {
            throw new InvalidArgumentException(
                    "同一个操作编号不能用于不同的操作"
            );
        }

        return Long.parseLong(stored.substring(binding.length()));
    }
}
