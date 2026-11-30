package com.vibestream.comment.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Component
public class HotCommentCacheStore {

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final HotCommentCacheProperties properties;
    private final Cache<Long, HotCommentCacheEntry> localCache;

    public HotCommentCacheStore(StringRedisTemplate redis, ObjectMapper objectMapper,
                                HotCommentCacheProperties properties) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.localCache = Caffeine.newBuilder()
                .maximumSize(properties.getLocalCacheMaxEntries())
                .expireAfterWrite(Duration.ofSeconds(properties.getLocalCacheTtlSeconds()))
                .build();
    }

    private static final DefaultRedisScript<Long> PUBLISH =
            new DefaultRedisScript<>("""
                if redis.call('GET', KEYS[2]) ~= ARGV[1] then
                    return 0
                end
                redis.call('SET', KEYS[1], ARGV[2], 'EX', ARGV[3])
                redis.call('DEL', KEYS[2])
                return 1
                """, Long.class);

    private static final DefaultRedisScript<Long> INVALIDATE =
            new DefaultRedisScript<>("""
                return redis.call('DEL', KEYS[1], KEYS[2])
                """, Long.class);

    public HotCommentCacheEntry get(long videoId) {
        var local = localCache.getIfPresent(videoId);
        if (local != null) {
            return local;
        }

        String json = redis.opsForValue().get(key(videoId));

        // null 表示没有缓存，不表示视频不存在。
        if (json == null) {
            return null;
        }

        try {
            var entry = objectMapper.readValue(
                    json, HotCommentCacheEntry.class);

            if (entry == null || entry.rows() == null
                    || entry.rows().size() > 21
                    || entry.rows().stream().anyMatch(row -> row == null)
                    || (!entry.videoExists() && !entry.rows().isEmpty())) {
                throw new IllegalStateException("热评缓存数据结构不合法");
            }

            localCache.put(videoId, entry);
            return entry;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("热评缓存反序列化失败", e);
        }
    }

    public boolean putIfCurrent(
            long videoId,
            String token,
            HotCommentCacheEntry entry) {

        String json;
        try {
            json = objectMapper.writeValueAsString(entry);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("热评缓存序列化失败", e);
        }

        Long result = redis.execute(
                PUBLISH,
                List.of(key(videoId), tokenKey(videoId)),
                token,
                json,
                Long.toString(ttl(entry).toSeconds())
        );

        if (Long.valueOf(1).equals(result)) {
            localCache.put(videoId, entry);
            return true;
        }
        return false;
    }
    private Duration ttl(HotCommentCacheEntry entry) {
        if (!entry.videoExists()) {
            return Duration.ofSeconds(
                    properties.getNotFoundTtlSeconds());
        }

        if (entry.rows().isEmpty()) {
            return Duration.ofSeconds(
                    properties.getEmptyTtlSeconds());
        }

        long jitter = ThreadLocalRandom.current().nextLong(
                properties.getJitterSeconds() + 1);

        return Duration.ofSeconds(
                properties.getTtlSeconds() + jitter);
    }

    private String key(long videoId) {
        return "comments:hot:first:v1:" + videoId;
    }

    public String beginRebuild(long videoId) {
        String token = UUID.randomUUID().toString();

        redis.opsForValue().set(
                tokenKey(videoId),
                token,
                Duration.ofSeconds(30)
        );

        return token;
    }

    private String tokenKey(long videoId) {
        return key(videoId) + ":rebuild-token";
    }

    public void invalidate(long videoId) {
        redis.execute(
                INVALIDATE,
                List.of(key(videoId), tokenKey(videoId))
        );
        localCache.invalidate(videoId);
    }
}
