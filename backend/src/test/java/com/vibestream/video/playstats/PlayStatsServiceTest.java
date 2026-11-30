package com.vibestream.video.playstats;

import com.vibestream.video.playstats.PlayStatsMapper.Snapshot;

import com.vibestream.video.playstats.PlayStatsRedisStore.DirtyMember;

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
    private final PlayStatsMapper mapper = mock(PlayStatsMapper.class);
    private final org.springframework.transaction.PlatformTransactionManager manager = mock(org.springframework.transaction.PlatformTransactionManager.class);
    private final PlayRanking ranking = mock(PlayRanking.class);
    private final PlayStatsService service = new PlayStatsService(store, mapper, manager, ranking);

    @Test
    void reportsCachePublishedStatusAndKeepEveryPlay() {
        when(mapper.published(7L)).thenReturn(true);
        service.report(7, "user:1");
        service.report(7, "user:1");
        verify(mapper, times(1)).published(7L);
        verify(store, times(2)).record(any(), eq(7L), eq("user:1"), anyLong());
    }

    @Test
    void invisibleVideosAreNegativelyCachedWithoutChangingStatistics() {
        assertThrows(com.vibestream.video.exception.VideoNotFoundException.class,
                () -> service.report(9, "user:1"));
        assertThrows(com.vibestream.video.exception.VideoNotFoundException.class,
                () -> service.report(9, "user:1"));
        verify(mapper, times(1)).published(9L);
        verifyNoInteractions(store, ranking);
    }

    @Test
    void databaseLookupFailureIsNotCachedAsInvisible() {
        when(mapper.published(7L)).thenThrow(new IllegalStateException("mysql down")).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> service.report(7, "user:1"));
        service.report(7, "user:1");
        verify(store, times(1)).record(any(), eq(7L), eq("user:1"), anyLong());
    }

    @Test
    void rankingFailureDoesNotFailRecordedPlay() {
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("rank unavailable"))
                .when(ranking).count(any(), anyLong());
        assertDoesNotThrow(() -> service.record(7, "user:1", Instant.now()));
        verify(store).record(any(), eq(7L), eq("user:1"), anyLong());
        verify(ranking).count(any(), eq(7L));
    }

    @Test
    void recordWritesOnlyRedisWithBeijingDate() {
        Instant acceptedAt = Instant.now().minusSeconds(30);
        LocalDate expectedDate = PlayStatsService.dateOf(acceptedAt);

        service.record(9, "user:123", acceptedAt);

        verify(store).record(
                eq(expectedDate),
                eq(9L),
                eq("user:123"),
                anyLong()
        );
        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void rejectsInvalidVideoId(long videoId) {
        assertThrows(InvalidArgumentException.class,
                () -> service.record(videoId, "user:123", Instant.now()));

        verifyNoInteractions(store, mapper);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "user", ":1", "user:", "User:1", "user:1 2", "user:1\n2"
    })
    void rejectsViewerWithoutStablePrefix(String viewerId) {
        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, viewerId, Instant.now()));

        verifyNoInteractions(store, mapper);
    }

    @Test
    void rejectsNullViewerAndOversizedViewer() {
        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, null, Instant.now()));
        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, "user:" + "a".repeat(129), Instant.now()));

        verifyNoInteractions(store, mapper);
    }

    @Test
    void rejectsMissingAcceptedAt() {
        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, "user:123", null));

        verifyNoInteractions(store, mapper);
    }

    @Test
    void rejectsFutureDate() {
        Instant future = Instant.now().plus(2, ChronoUnit.DAYS);

        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, "user:123", future));

        verifyNoInteractions(store, mapper);
    }

    @Test
    void rejectsEventOutsideRetentionWindowBeforeRedisWrite() {
        Instant tooOld = Instant.now().minus(
                PlayStatsService.RETENTION_DAYS + 2L,
                ChronoUnit.DAYS
        );

        assertThrows(InvalidArgumentException.class,
                () -> service.record(1, "user:123", tooOld));

        verifyNoInteractions(store, mapper);
    }

    @Test
    void flushCommitsOneBoundedBatch() {
        var member = new DirtyMember(LocalDate.of(2026, 11, 13), 7);
        var snapshot = new Snapshot(member.playDate(), 7, 10, 3);
        when(store.dirtyMembers(100)).thenReturn(List.of(member));
        when(store.snapshot(member)).thenReturn(snapshot);

        assertEquals(1, service.flushOnce());

        var order = inOrder(mapper, manager, store);
        order.verify(mapper).upsert(List.of(snapshot));
        order.verify(manager).commit(any());
        order.verify(store).ack(snapshot);
    }

    @Test
    void snapshotFailureKeepsDirtyAndDoesNotCallDatabase() {
        var member = new DirtyMember(LocalDate.of(2026, 11, 13), 7);
        when(store.dirtyMembers(100)).thenReturn(List.of(member));
        when(store.snapshot(member))
                .thenThrow(new IllegalStateException("redis timeout"));

        assertEquals(0, service.flushOnce());

        verifyNoInteractions(mapper);
    }

    @Test
    void scheduledFlushIsBoundedToFiniteBatches() {
        List<DirtyMember> members = IntStream.rangeClosed(1, 100)
                .mapToObj(id -> new DirtyMember(
                        LocalDate.of(2026, 11, 13), id))
                .toList();
        when(store.dirtyMembers(100)).thenReturn(members);
        when(store.snapshot(any(DirtyMember.class)))
                .thenAnswer(invocation -> {
                    DirtyMember member = invocation.getArgument(0);
                    return new Snapshot(
                            member.playDate(), member.videoId(), 1, 1);
                });

        service.flushDirty();

        verify(mapper, times(5)).upsert(anyList());
    }

    @Test
    void databaseFailureStopsRunWithoutThrowing() {
        var member = new DirtyMember(LocalDate.of(2026, 11, 13), 7);
        when(store.dirtyMembers(100)).thenReturn(List.of(member));
        when(store.snapshot(member))
                .thenReturn(new Snapshot(member.playDate(), 7, 1, 1));
        doThrow(new IllegalStateException("mysql down"))
                .when(mapper).upsert(anyList());

        assertDoesNotThrow(service::flushDirty);

        verify(mapper, times(1)).upsert(anyList());
        verify(store, never()).ack(any());
    }

    @Test
    void commitFailureKeepsDirty() {
        var key = new DirtyMember(LocalDate.of(2026, 11, 13), 7);
        when(store.dirtyMembers(100)).thenReturn(List.of(key));
        when(store.snapshot(key)).thenReturn(new Snapshot(key.playDate(), 7, 10, 3));
        doThrow(new IllegalStateException("commit failed")).when(manager).commit(any());
        assertThrows(IllegalStateException.class, service::flushOnce);
        verify(store, never()).ack(any());
    }

    @Test
    void acknowledgementFailureAllowsRemainingItemsToFinish() {
        var date = LocalDate.of(2026, 11, 13);
        var first = new DirtyMember(date, 7);
        var second = new DirtyMember(date, 8);
        var a = new Snapshot(date, 7, 1, 1);
        var b = new Snapshot(date, 8, 1, 1);
        when(store.dirtyMembers(100)).thenReturn(List.of(first, second));
        when(store.snapshot(first)).thenReturn(a);
        when(store.snapshot(second)).thenReturn(b);
        doThrow(new IllegalStateException("redis down")).when(store).ack(a);
        service.flushOnce();
        verify(store).ack(b);
    }
}
