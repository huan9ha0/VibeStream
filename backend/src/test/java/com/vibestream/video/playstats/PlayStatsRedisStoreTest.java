package com.vibestream.video.playstats;

import com.vibestream.video.playstats.PlayStatsMapper.Snapshot;

import com.vibestream.video.playstats.PlayStatsRedisStore.DirtyMember;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PlayStatsRedisStoreTest {

    private static final LocalDate DATE = LocalDate.of(2026, 11, 13);

    @Test
    void recordPassesPvUvAndDirtyKeys() {
        var redis = new CapturingRedis(1L);
        var store = new PlayStatsRedisStore(redis);

        store.record(DATE, 7, "user:abc", 1234L);

        var call = redis.calls.get(0);
        assertEquals(List.of(
                "vibestream:playstats:v1:pv:2026-11-13:7",
                "vibestream:playstats:v1:uv:2026-11-13:7",
                "vibestream:playstats:v1:dirty"
        ), call.keys());
        assertArrayEquals(
                new Object[]{"user:abc", "1234", "2026-11-13:7",
                        Long.toString(PlayStatsService.retentionDeadline(DATE).getEpochSecond())},
                call.args()
        );
    }

    @Test
    void snapshotMapsPvAndUvFromRedis() {
        var redis = new CapturingRedis(List.of("12", "34"));
        var store = new PlayStatsRedisStore(redis);

        var snapshot = store.snapshot(new DirtyMember(DATE, 7));

        assertEquals(new Snapshot(DATE, 7, 12, 34), snapshot);

        var call = redis.calls.get(0);
        assertEquals(List.of(
                "vibestream:playstats:v1:pv:2026-11-13:7",
                "vibestream:playstats:v1:uv:2026-11-13:7"
        ), call.keys());
        assertArrayEquals(new Object[0], call.args());
    }

    @Test
    void dirtyMembersPassesLimitAndRemovesMalformedMembers() {
        var redis = new CapturingRedis(
                List.of("2026-11-13:7", "bad-member", "2026-11-14:8"),
                0L
        );
        var store = new PlayStatsRedisStore(redis);

        var keys = store.dirtyMembers(100);

        assertEquals(List.of(
                new DirtyMember(DATE, 7),
                new DirtyMember(LocalDate.of(2026, 11, 14), 8)
        ), keys);

        var select = redis.calls.get(0);
        assertEquals(List.of(PlayStatsRedisStore.DIRTY_KEY), select.keys());
        assertArrayEquals(new Object[]{"100"}, select.args());

        var remove = redis.calls.get(1);
        assertEquals(List.of(PlayStatsRedisStore.DIRTY_KEY), remove.keys());
        assertArrayEquals(new Object[]{"bad-member"}, remove.args());
    }

    @Test
    void ackPassesSnapshotVersionAndExpiry() {
        var redis = new CapturingRedis(1L);
        var store = new PlayStatsRedisStore(redis);

        assertTrue(store.ack(new Snapshot(DATE, 7, 12, 34), 999L));

        var call = redis.calls.get(0);
        assertEquals(List.of(
                "vibestream:playstats:v1:pv:2026-11-13:7",
                "vibestream:playstats:v1:dirty",
                "vibestream:playstats:v1:uv:2026-11-13:7"
        ), call.keys());
        assertArrayEquals(new Object[]{
                "12",
                "2026-11-13:7",
                "999",
                Long.toString(PlayStatsService.retentionDeadline(DATE).getEpochSecond())
        }, call.args());
    }

    private record Call(
            List<String> keys,
            Object[] args
    ) {
    }

    private static final class CapturingRedis extends StringRedisTemplate {

        private final Deque<Object> results = new ArrayDeque<>();
        private final List<Call> calls = new ArrayList<>();

        private CapturingRedis(Object... results) {
            for (Object result : results) {
                this.results.add(result);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T execute(
                RedisScript<T> script,
                List<String> keys,
                Object... args
        ) {
            calls.add(new Call(List.copyOf(keys), args.clone()));
            return (T) results.removeFirst();
        }
    }
}
