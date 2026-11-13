package com.vibestream.video.playstats;

import com.vibestream.common.exception.InvalidArgumentException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PlayStatsServiceTest {

    private final PlayStatsRedisStore store = mock(PlayStatsRedisStore.class);
    private final PlayStatsFlushWriter writer = mock(PlayStatsFlushWriter.class);
    private final PlayStatsService service = new PlayStatsService(store, writer);

    @Test
    void recordWritesOnlyRedisWithBeijingDate() {
        Instant acceptedAt = Instant.now().minusSeconds(30);
        LocalDate expectedDate = PlayStatsDates.dateOf(acceptedAt);

        service.record(9, "user:123", acceptedAt);

        verify(store).record(
                eq(expectedDate),
                eq(9L),
                eq("user:123"),
                anyLong()
        );
        verifyNoInteractions(writer);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void rejectsInvalidVideoId(long videoId) {
        assertThrows(InvalidArgumentException.class,
                () -> service.record(videoId, "user:123", Instant.now()));

        verifyNoInteractions(store, writer);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "user", ":1", "user:", "User:1", "user:1 2", "user:1\n2"
    })
    void rejectsViewerWithoutStablePrefix(String viewerId) {
        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, viewerId, Instant.now()));

        verifyNoInteractions(store, writer);
    }

    @Test
    void rejectsNullViewerAndOversizedViewer() {
        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, null, Instant.now()));
        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, "user:" + "a".repeat(129), Instant.now()));

        verifyNoInteractions(store, writer);
    }

    @Test
    void rejectsMissingAcceptedAt() {
        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, "user:123", null));

        verifyNoInteractions(store, writer);
    }

    @Test
    void rejectsFutureDate() {
        Instant future = Instant.now().plus(2, ChronoUnit.DAYS);

        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, "user:123", future));

        verifyNoInteractions(store, writer);
    }

    @Test
    void rejectsEventOutsideRetentionWindowBeforeRedisWrite() {
        Instant tooOld = Instant.now().minus(
                PlayStatsDates.RETENTION_DAYS + 2L,
                ChronoUnit.DAYS
        );

        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, "user:123", tooOld));

        verifyNoInteractions(store, writer);
    }

    @Test
    void flushCommitsOneBoundedBatch() {
        var member = new PlayStatsDirtyMember(LocalDate.of(2026, 11, 13), 7);
        var snapshot = new PlayStatsSnapshot(member.playDate(), 7, 10, 3);
        when(store.dirtyMembers(100)).thenReturn(List.of(member));
        when(store.snapshot(member)).thenReturn(snapshot);

        assertEquals(1, service.flushOnce());

        verify(writer).write(List.of(snapshot));
    }

    @Test
    void snapshotFailureKeepsDirtyAndDoesNotCallDatabase() {
        var member = new PlayStatsDirtyMember(LocalDate.of(2026, 11, 13), 7);
        when(store.dirtyMembers(100)).thenReturn(List.of(member));
        when(store.snapshot(member))
                .thenThrow(new IllegalStateException("redis timeout"));

        assertEquals(0, service.flushOnce());

        verifyNoInteractions(writer);
    }

    @Test
    void scheduledFlushIsBoundedToFiniteBatches() {
        List<PlayStatsDirtyMember> members = IntStream.rangeClosed(1, 100)
                .mapToObj(id -> new PlayStatsDirtyMember(
                        LocalDate.of(2026, 11, 13), id))
                .toList();
        when(store.dirtyMembers(100)).thenReturn(members);
        when(store.snapshot(any(PlayStatsDirtyMember.class)))
                .thenAnswer(invocation -> {
                    PlayStatsDirtyMember member = invocation.getArgument(0);
                    return new PlayStatsSnapshot(
                            member.playDate(), member.videoId(), 1, 1);
                });

        service.flushDirty();

        verify(writer, times(5)).write(anyList());
    }

    @Test
    void databaseFailureStopsRunWithoutThrowing() {
        var member = new PlayStatsDirtyMember(LocalDate.of(2026, 11, 13), 7);
        when(store.dirtyMembers(100)).thenReturn(List.of(member));
        when(store.snapshot(member))
                .thenReturn(new PlayStatsSnapshot(member.playDate(), 7, 1, 1));
        doThrow(new IllegalStateException("mysql down"))
                .when(writer).write(anyList());

        assertDoesNotThrow(service::flushDirty);

        verify(writer, times(1)).write(anyList());
    }
}
