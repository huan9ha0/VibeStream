package com.vibestream.video.playstats;

import com.vibestream.video.playstats.PlayStatsMapper.Snapshot;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.regex.Pattern;
import java.util.ArrayList;
import java.util.List;

/**
 * 播放统计的 Redis 读写入口。
 *
 * <p>写入时显式 PERSIST PV 与 UV 两个 key，确保 dirty 期间不会因为之前的 TTL
 * 过期；只有数据库提交后的 compare-and-ack 才会设置绝对过期时间。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PlayStatsRedisStore {
    record DirtyMember(LocalDate playDate, long videoId) {
        String member() { return PlayStatsRedisStore.member(playDate, videoId); }
    }
    private static final Pattern MEMBER = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2}):([1-9]\\d*)"
    );

    static String member(LocalDate playDate, long videoId) {
        return playDate + ":" + videoId;
    }

    /**
     * 解析 dirty ZSET 的全局成员，非法成员返回 null 由调用方清理。
     */
    static DirtyMember parseMember(String member) {
        if (member == null) {
            return null;
        }

        var matcher = MEMBER.matcher(member);
        if (!matcher.matches()) {
            return null;
        }

        try {
            LocalDate playDate = LocalDate.parse(matcher.group(1));
            long videoId = Long.parseLong(matcher.group(2));

            if (videoId <= 0) {
                return null;
            }

            return new DirtyMember(playDate, videoId);
        } catch (RuntimeException exception) {
            return null;
        }
    }


    private static final String KEY_PREFIX = "vibestream:playstats:v1:";
    static final String DIRTY_KEY = KEY_PREFIX + "dirty";

    /**
     * 原子累加 PV、把观众加入当日 HLL，并用 NX 记录第一次变 dirty 的时间。
     */
    private static final DefaultRedisScript<Long> RECORD = new DefaultRedisScript<>("""
            if tonumber(redis.call('TIME')[1]) >= tonumber(ARGV[4]) then
                return redis.error_reply('play stats retention window closed')
            end
            local pv = redis.call('INCR', KEYS[1])
            redis.call('PERSIST', KEYS[1])
            redis.call('PFADD', KEYS[2], ARGV[1])
            redis.call('PERSIST', KEYS[2])
            redis.call('ZADD', KEYS[3], 'NX', ARGV[2], ARGV[3])
            return pv
            """, Long.class);

    /**
     * 在同一个 Lua 原子操作中读取 PV 与 UV，避免两者来自不同的时间点。
     */
    private static final DefaultRedisScript<List> SNAPSHOT = new DefaultRedisScript<>("""
            local pv = redis.call('GET', KEYS[1])
            local uv = redis.call('PFCOUNT', KEYS[2])
            return { pv or '0', tostring(uv) }
            """, List.class);

    /**
     * 按 score 升序取出最早的 dirty 成员。
     */
    private static final DefaultRedisScript<List> SELECT_DIRTY = new DefaultRedisScript<>("""
            return redis.call('ZRANGE', KEYS[1], 0, tonumber(ARGV[1]) - 1)
            """, List.class);

    /**
     * 数据库提交后确认快照。PV 未变化才移除 dirty 并设置绝对过期时间；
     * 否则说明提交后又发生了播放，重新排到队尾等待下一轮。
     */
    private static final DefaultRedisScript<Long> ACK = new DefaultRedisScript<>("""
            local current = redis.call('GET', KEYS[1])
            if not current then
                current = '0'
            end

            if current ~= ARGV[1] then
                redis.call('ZADD', KEYS[2], 'XX', ARGV[3], ARGV[2])
                return 0
            end

            redis.call('ZREM', KEYS[2], ARGV[2])
            redis.call('EXPIREAT', KEYS[1], ARGV[4])
            redis.call('EXPIREAT', KEYS[3], ARGV[4])
            return 1
            """, Long.class);

    private static final DefaultRedisScript<Long> REMOVE_DIRTY = new DefaultRedisScript<>("""
            return redis.call('ZREM', KEYS[1], ARGV[1])
            """, Long.class);

    private final StringRedisTemplate redis;

    public void record(
            LocalDate playDate,
            long videoId,
            String viewerId,
            long dirtyScoreMillis
    ) {
        redis.execute(
                RECORD,
                List.of(
                        pvKey(playDate, videoId),
                        uvKey(playDate, videoId),
                        DIRTY_KEY
                ),
                viewerId,
                Long.toString(dirtyScoreMillis),
                PlayStatsRedisStore.member(playDate, videoId),
                Long.toString(PlayStatsService.retentionDeadline(playDate).getEpochSecond())
        );
    }

    @SuppressWarnings("unchecked")
    public List<DirtyMember> dirtyMembers(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("批量大小必须大于0");
        }

        List<String> members = (List<String>) redis.execute(
                SELECT_DIRTY,
                List.of(DIRTY_KEY),
                Integer.toString(limit)
        );

        if (members == null || members.isEmpty()) {
            return List.of();
        }

        List<DirtyMember> keys = new ArrayList<>(members.size());
        for (String member : members) {
            DirtyMember key = PlayStatsRedisStore.parseMember(member);

            if (key == null) {
                // 非法成员无法提交；移除后避免长期占据队首。
                log.warn("移除无法解析的播放统计 dirty 成员：{}", member);
                redis.execute(REMOVE_DIRTY, List.of(DIRTY_KEY), member);
                continue;
            }

            keys.add(key);
        }

        return keys;
    }

    @SuppressWarnings("unchecked")
    public Snapshot snapshot(DirtyMember key) {
        List<String> values = (List<String>) redis.execute(
                SNAPSHOT,
                List.of(
                        pvKey(key.playDate(), key.videoId()),
                        uvKey(key.playDate(), key.videoId())
                )
        );

        if (values == null || values.size() < 2) {
            throw new IllegalStateException(
                    "播放统计快照返回不完整：" + key.member()
            );
        }

        return new Snapshot(
                key.playDate(),
                key.videoId(),
                parseCount(values.get(0), key),
                parseCount(values.get(1), key)
        );
    }

    public boolean ack(Snapshot snapshot) {
        return ack(snapshot, System.currentTimeMillis());
    }

    boolean ack(Snapshot snapshot, long nowMillis) {
        Long result = redis.execute(
                ACK,
                List.of(
                        pvKey(snapshot.playDate(), snapshot.videoId()),
                        DIRTY_KEY,
                        uvKey(snapshot.playDate(), snapshot.videoId())
                ),
                Long.toString(snapshot.pv()),
                snapshot.member(),
                Long.toString(nowMillis),
                Long.toString(
                        PlayStatsService.retentionDeadline(snapshot.playDate()).getEpochSecond()
                )
        );

        return Long.valueOf(1L).equals(result);
    }

    static String pvKey(LocalDate playDate, long videoId) {
        return KEY_PREFIX + "pv:" + playDate + ":" + videoId;
    }

    static String uvKey(LocalDate playDate, long videoId) {
        return KEY_PREFIX + "uv:" + playDate + ":" + videoId;
    }

    private static long parseCount(String value, DirtyMember key) {
        if (value == null || value.isBlank()) {
            return 0L;
        }

        try {
            long count = Long.parseLong(value);

            if (count < 0) {
                throw new NumberFormatException("negative");
            }

            return count;
        } catch (NumberFormatException exception) {
            throw new IllegalStateException(
                    "播放统计快照数值不合法：" + key.member(),
                    exception
            );
        }
    }
}
