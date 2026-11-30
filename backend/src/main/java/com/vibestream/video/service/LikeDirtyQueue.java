package com.vibestream.video.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 待汇总视频的延迟队列（Redis ZSET）+ 租约。
 *
 * <p>两个 ZSET：
 * <ul>
 *   <li>{@code pending}：score = 最早可汇总时间（now + T），负责「按视频去抖」；</li>
 *   <li>{@code processing}：score = 租约截止时间（now + lease），负责「领取后崩溃可恢复」。</li>
 * </ul>
 *
 * <p>领取是原子操作：从 pending 删除的同时写入 processing，二者不会出现中间态。
 */
@Component
public class LikeDirtyQueue {

    static final String PENDING = "vibestream:like:dirty";
    static final String PROCESSING = "vibestream:like:dirty:leased";

    private static final DefaultRedisScript<Long> MARK = new DefaultRedisScript<>();
    private static final DefaultRedisScript<List> CLAIM = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> COMPLETE = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> REQUEUE = new DefaultRedisScript<>();

    static {
        MARK.setLocation(new ClassPathResource("redis/mark-like-dirty.lua"));
        MARK.setResultType(Long.class);
        CLAIM.setLocation(new ClassPathResource("redis/claim-like-dirty.lua"));
        CLAIM.setResultType(List.class);
        COMPLETE.setLocation(new ClassPathResource("redis/complete-like-dirty.lua"));
        COMPLETE.setResultType(Long.class);
        REQUEUE.setLocation(new ClassPathResource("redis/requeue-expired-like-dirty.lua"));
        REQUEUE.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final long delayMillis;
    private final long leaseMillis;
    private final long retryDelayMillis;

    public LikeDirtyQueue(
            StringRedisTemplate redis,
            @Value("${vibestream.video.like.aggregate-delay-seconds:2}") long delaySeconds,
            @Value("${vibestream.video.like.aggregate-lease-seconds:30}") long leaseSeconds,
            @Value("${vibestream.video.like.aggregate-retry-delay-seconds:1}") long retryDelaySeconds) {
        this.redis = redis;
        this.delayMillis = Math.max(1, delaySeconds) * 1000L;
        this.leaseMillis = Math.max(1, leaseSeconds) * 1000L;
        this.retryDelayMillis = Math.max(1, retryDelaySeconds) * 1000L;
    }

    /** 标记视频待汇总；已在队列中则保留原到期时间（不延后）。 */
    public void markDirty(long videoId) {
        redis.execute(MARK, List.of(PENDING), Long.toString(videoId), Long.toString(delayMillis));
    }

    /** 原子领取至多 batch 个已到期的视频，并为其加上租约。 */
    @SuppressWarnings("unchecked")
    public List<Long> claimDue(int batch) {
        List<Object> raw = redis.execute(CLAIM, List.of(PENDING, PROCESSING),
                Integer.toString(batch), Long.toString(leaseMillis));
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().map(value -> Long.parseLong(value.toString())).toList();
    }

    /** 汇总成功（含「无变化」）后释放租约。 */
    public void complete(long videoId) {
        redis.execute(COMPLETE, List.of(PROCESSING), Long.toString(videoId));
    }

    /** 把租约过期的成员放回待汇总；返回本轮处理的条数。 */
    public int requeueExpired(int batch) {
        Long count = redis.execute(REQUEUE, List.of(PROCESSING, PENDING),
                Integer.toString(batch), Long.toString(retryDelayMillis));
        return count == null ? 0 : count.intValue();
    }

    /**
     * 距离下一个到期项还有多少毫秒，用于决定 worker 睡多久。
     * 返回 0 表示已有到期项；没有元素时返回 cap。
     */
    public long millisUntilNextDue(long capMillis) {
        Double score = headScore(PENDING);
        if (score == null) {
            return capMillis;
        }
        long wait = score.longValue() - System.currentTimeMillis();
        return Math.max(0, Math.min(wait, capMillis));
    }

    private Double headScore(String key) {
        var first = redis.opsForZSet().rangeWithScores(key, 0, 0);
        if (first == null || first.isEmpty()) {
            return null;
        }
        ZSetOperations.TypedTuple<String> head = first.iterator().next();
        return head.getScore();
    }

    /** 待汇总积压量。 */
    public long pendingSize() {
        Long size = redis.opsForZSet().zCard(PENDING);
        return size == null ? 0 : size;
    }

    /** 处理中数量；持续增长说明有 worker 卡死。 */
    public long processingSize() {
        Long size = redis.opsForZSet().zCard(PROCESSING);
        return size == null ? 0 : size;
    }

    /** 最早到期项的超期毫秒数（> 0 表示汇总已落后）。 */
    public long overdueMillis() {
        Double score = headScore(PENDING);
        if (score == null) {
            return 0;
        }
        return System.currentTimeMillis() - score.longValue();
    }

    /**
     * 从给定候选中挑出「不在任何队列里」的视频。
     *
     * <p>对账专用：大多数 dirty 视频只是「刚被标记、还在等 2 秒去抖」，直接汇总会绕过去抖，
     * 把热点视频的汇总频率重新拉高。所以只处理两个队列里都找不到的（真正丢了事件）。
     */
    public List<Long> missingFromQueues(List<Long> videoIds) {
        if (videoIds.isEmpty()) {
            return List.of();
        }
        List<Object> result = redis.executePipelined((org.springframework.data.redis.core.RedisCallback<Object>) connection -> {
            var serializer = redis.getStringSerializer();
            for (Long videoId : videoIds) {
                byte[] member = serializer.serialize(Long.toString(videoId));
                connection.zSetCommands().zScore(serializer.serialize(PENDING), member);
                connection.zSetCommands().zScore(serializer.serialize(PROCESSING), member);
            }
            return null;
        });
        List<Long> missing = new java.util.ArrayList<>();
        for (int i = 0; i < videoIds.size(); i++) {
            Object pendingScore = result.get(i * 2);
            Object processingScore = result.get(i * 2 + 1);
            if (pendingScore == null && processingScore == null) {
                missing.add(videoIds.get(i));
            }
        }
        return missing;
    }
}
