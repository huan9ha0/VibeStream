package com.vibestream.video.playstats;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Component
@RequiredArgsConstructor
public class PlayRanking {
    private static final String PREFIX = "vibestream:playrank:v1:";
    private static final String ACTIVE = PREFIX + "active-week";
    private final StringRedisTemplate redis;

    // 北京时间跨日后不再改写已封榜日期。待切换的周榜设置兜底过期时间。
    private static final DefaultRedisScript<Long> COUNT = new DefaultRedisScript<>("""
            local now = tonumber(redis.call('TIME')[1])
            local start = tonumber(ARGV[2])
            if now < start or now >= start + 86400 then return 0 end
            redis.call('ZINCRBY', KEYS[1], 1, ARGV[1])
            redis.call('EXPIREAT', KEYS[1], start + 8 * 86400)
            redis.call('ZINCRBY', KEYS[2], 1, ARGV[1])
            if redis.call('GET', KEYS[3]) ~= ARGV[3] then
                redis.call('EXPIREAT', KEYS[2], start + 8 * 86400)
            end
            return 1
            """, Long.class);

    private static final DefaultRedisScript<Long> SWITCH = new DefaultRedisScript<>("""
            local now = tonumber(redis.call('TIME')[1])
            local start = tonumber(ARGV[2])
            if now < start or now >= start + 86400 then return 0 end
            local old = redis.call('GET', KEYS[1])
            if old == ARGV[1] then return 0 end
            -- KEYS[3] 是今天，4..10 是前七天。补裁仍在保留期内的历史榜。
            for i = 4, 10 do redis.call('ZREMRANGEBYRANK', KEYS[i], 0, -501) end
            redis.call('ZUNIONSTORE', KEYS[2], 7, unpack(KEYS, 3, 9))
            redis.call('SET', KEYS[1], ARGV[1])
            if old then redis.call('UNLINK', ARGV[3] .. old) end
            return 1
            """, Long.class);

    void count(LocalDate date, long videoId) {
        redis.execute(COUNT, List.of(dayKey(date), PREFIX + "week:" + date, ACTIVE),
                Long.toString(videoId), start(date), date.toString());
    }

    // 一分钟内补做启动、跨日或失败后的切换；同一天重复调用只检查指针。
    @Scheduled(fixedDelay = 60000)
    public void refreshWeek() {
        LocalDate date = LocalDate.now(PlayStatsService.BEIJING);
        List<String> keys = new ArrayList<>();
        keys.add(ACTIVE);
        keys.add(PREFIX + "week:" + date);
        for (int i = 0; i <= 7; i++) keys.add(dayKey(date.minusDays(i)));
        redis.execute(SWITCH, keys, date.toString(), start(date), PREFIX + "week:");
    }

    private static String dayKey(LocalDate date) {
        return PREFIX + "day:" + date;
    }

    private static String start(LocalDate date) {
        return Long.toString(date.atStartOfDay(PlayStatsService.BEIJING).toEpochSecond());
    }
}
