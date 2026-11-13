package com.vibestream.video.playstats;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.*;

class PlayStatsFlushWriterTest {

    private final PlayStatsMapper mapper = mock(PlayStatsMapper.class);
    private final PlayStatsRedisStore store = mock(PlayStatsRedisStore.class);
    private final PlayStatsFlushWriter writer =
            new PlayStatsFlushWriter(mapper, store);

    private final PlayStatsSnapshot first = new PlayStatsSnapshot(
            LocalDate.of(2026, 11, 13), 1, 10, 2);
    private final PlayStatsSnapshot second = new PlayStatsSnapshot(
            LocalDate.of(2026, 11, 13), 2, 20, 4);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void acknowledgesOnlyAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();

        writer.write(List.of(first));

        verify(mapper).upsert(List.of(first));
        verifyNoInteractions(store);

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);

        verify(store).ack(first);
    }

    @Test
    void rollbackDoesNotAcknowledge() {
        TransactionSynchronizationManager.initSynchronization();

        writer.write(List.of(first));
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(synchronization -> synchronization.afterCompletion(
                        TransactionSynchronization.STATUS_ROLLED_BACK
                ));

        verifyNoInteractions(store);
    }

    @Test
    void ackFailureDoesNotStopOtherSnapshots() {
        TransactionSynchronizationManager.initSynchronization();
        doThrow(new IllegalStateException("redis down"))
                .when(store).ack(first);

        writer.write(List.of(first, second));
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);

        verify(store).ack(first);
        verify(store).ack(second);
    }

    @Test
    void directCallWithoutSynchronizationCannotAcknowledge() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> writer.write(List.of(first)));
        verifyNoInteractions(store);
    }

    @Test
    void emptyBatchDoesNothing() {
        assertDoesNotThrow(() -> writer.write(List.of()));

        verifyNoInteractions(mapper, store);
    }
}
