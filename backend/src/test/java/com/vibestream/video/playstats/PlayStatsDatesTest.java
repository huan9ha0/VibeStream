package com.vibestream.video.playstats;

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
                PlayStatsDates.dateOf(instant)
        );
    }

    @Test
    void retentionDeadlineIsAtLeastEightDaysAfterDateCloses() {
        LocalDate date = LocalDate.of(2026, 11, 13);
        Instant close = date.plusDays(1)
                .atStartOfDay(PlayStatsDates.BEIJING)
                .toInstant();

        assertEquals(
                close.plus(PlayStatsDates.RETENTION_DAYS, ChronoUnit.DAYS),
                PlayStatsDates.retentionDeadline(date)
        );
    }

    @Test
    void parsesOnlyCanonicalDirtyMembers() {
        assertEquals(
                new PlayStatsDirtyMember(LocalDate.of(2026, 11, 13), 7),
                PlayStatsDates.parseMember("2026-11-13:7")
        );
        assertNull(PlayStatsDates.parseMember(null));
        assertNull(PlayStatsDates.parseMember("bad"));
        assertNull(PlayStatsDates.parseMember("2026-11-13:0"));
        assertNull(PlayStatsDates.parseMember("2026-11-13:07"));
        assertNull(PlayStatsDates.parseMember("2026-11-13:-1"));
        assertNull(PlayStatsDates.parseMember("2026-11-13:1:2"));
        assertNull(PlayStatsDates.parseMember("2026-13-40:1"));
    }
}
