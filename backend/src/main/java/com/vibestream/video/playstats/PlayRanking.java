package com.vibestream.video.playstats;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.service.MediaUrlService;
import com.vibestream.video.mapper.CreatorWorksMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@Slf4j
public class PlayRanking {
    private static final String PREFIX = "vibestream:playrank:v1:";
    private static final String ACTIVE = PREFIX + "active-week";
    private final StringRedisTemplate redis;
    private final CreatorWorksMapper cards;
    private final MediaUrlService media;
    private final ExecutorService refreshExecutor = Executors.newSingleThreadExecutor();
    // 周榜沿用最近一次成功结果，日榜的缓存键包含日期，避免跨日展示昨天的日榜。
    private final LoadingCache<Key, Board> cache = Caffeine.newBuilder()
            .maximumSize(3).expireAfterWrite(Duration.ofMinutes(5))
            .executor(refreshExecutor).build(this::loadBoard);

    record Key(String period, LocalDate date) {}
    public record Author(String id, String nickname) {}
    public record Item(int rank, String id, String caption, Author author, String coverUrl, long pv) {}
    public record Board(LocalDate date, List<Item> items) {}

    private static final DefaultRedisScript<List> READ = new DefaultRedisScript<>("""
            local date = ARGV[1]
            local key = KEYS[2]
            if ARGV[2] == 'week' then
                date = redis.call('GET', KEYS[1])
                if not date then return {} end
                key = ARGV[3] .. date
            end
            local result = {date}
            local entries = redis.call('ZREVRANGE', key, 0, 49, 'WITHSCORES')
            for _, value in ipairs(entries) do table.insert(result, value) end
            return result
            """, List.class);

    public Board board(String period) {
        if (!"day".equals(period) && !"week".equals(period))
            throw new InvalidArgumentException("榜单类型只能是 day 或 week");
        return cache.get(new Key(period, "day".equals(period) ? LocalDate.now(PlayStatsService.BEIJING) : null));
    }

    @SuppressWarnings("unchecked")
    private Board loadBoard(Key key) {
        LocalDate today = key.date() == null ? LocalDate.now(PlayStatsService.BEIJING) : key.date();
        List<String> entries = (List<String>) redis.execute(READ, List.of(ACTIVE, dayKey(today)),
                today.toString(), key.period(), PREFIX + "week:");
        if (entries == null || entries.isEmpty())
            throw new DataAccessResourceFailureException("周榜尚未生成");
        LocalDate date = LocalDate.parse(entries.getFirst());
        List<Long> ids = new ArrayList<>();
        for (int i = 1; i < entries.size(); i += 2) ids.add(Long.valueOf(entries.get(i)));
        if (ids.isEmpty()) return new Board(date, List.of());
        Map<Long, CreatorWorksMapper.RankedCard> visible = cards.rankedCards(ids).stream()
                .collect(Collectors.toMap(CreatorWorksMapper.RankedCard::id, Function.identity()));
        List<Item> items = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            var card = visible.get(ids.get(i));
            if (card == null) continue;
            String cover = card.objectKey() == null ? "/images/default-cover.png"
                    : media.createReadUrl(card.bucket(), card.objectKey()).url();
            items.add(new Item(items.size() + 1, Long.toString(card.id()), card.caption(),
                    new Author(Long.toString(card.authorId()), card.nickname()), cover,
                    Long.parseLong(entries.get(2 + i * 2))));
        }
        return new Board(date, List.copyOf(items));
    }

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
    public void refreshWeek() {
        LocalDate date = LocalDate.now(PlayStatsService.BEIJING);
        List<String> keys = new ArrayList<>();
        keys.add(ACTIVE);
        keys.add(PREFIX + "week:" + date);
        for (int i = 0; i <= 7; i++) keys.add(dayKey(date.minusDays(i)));
        redis.execute(SWITCH, keys, date.toString(), start(date), PREFIX + "week:");
    }

    @Scheduled(fixedDelay = 60000)
    public void refreshBoards() {
        try {
            refreshWeek();
        } catch (RuntimeException error) {
            log.warn("周榜切换失败，保留旧周榜", error);
        }
        cache.refresh(new Key("day", LocalDate.now(PlayStatsService.BEIJING)));
        cache.refresh(new Key("week", null));
    }

    @PreDestroy
    public void stop() { refreshExecutor.shutdownNow(); }

    private static String dayKey(LocalDate date) {
        return PREFIX + "day:" + date;
    }

    private static String start(LocalDate date) {
        return Long.toString(date.atStartOfDay(PlayStatsService.BEIJING).toEpochSecond());
    }
}
