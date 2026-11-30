package com.vibestream.video.playstats;

import com.vibestream.video.playstats.PlayStatsRedisStore.DirtyMember;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.*;

class PlayStatsDatesTest {

    @Test
    void usesBeijingDateAcrossUtcMidnight() {
        Instant instant = Instant.parse("2026-11-12T16:30:00Z");

        assertEquals(
                LocalDate.of(2026, 11, 13),
                PlayStatsService.dateOf(instant)
        );
    }

    @Test
    void retentionDeadlineIsAtLeastEightDaysAfterDateCloses() {
        LocalDate date = LocalDate.of(2026, 11, 13);
        Instant close = date.plusDays(1)
                .atStartOfDay(PlayStatsService.BEIJING)
                .toInstant();

        assertEquals(
                close.plus(PlayStatsService.RETENTION_DAYS, ChronoUnit.DAYS),
                PlayStatsService.retentionDeadline(date)
        );
    }

    @Test
    void parsesOnlyCanonicalDirtyMembers() {
        assertEquals(
                new DirtyMember(LocalDate.of(2026, 11, 13), 7),
                PlayStatsRedisStore.parseMember("2026-11-13:7")
        );
        assertNull(PlayStatsRedisStore.parseMember(null));
        assertNull(PlayStatsRedisStore.parseMember("bad"));
        assertNull(PlayStatsRedisStore.parseMember("2026-11-13:0"));
        assertNull(PlayStatsRedisStore.parseMember("2026-11-13:07"));
        assertNull(PlayStatsRedisStore.parseMember("2026-11-13:-1"));
        assertNull(PlayStatsRedisStore.parseMember("2026-11-13:1:2"));
        assertNull(PlayStatsRedisStore.parseMember("2026-13-40:1"));
    }
}
