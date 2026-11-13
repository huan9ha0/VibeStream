package com.vibestream.video.playstats;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

/**
 * 把一批 Redis 快照写入 MySQL，并且只在事务提交成功后确认 Redis dirty。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PlayStatsFlushWriter {

    private final PlayStatsMapper mapper;
    private final PlayStatsRedisStore store;

    @Transactional(rollbackFor = Exception.class)
    public void write(List<PlayStatsSnapshot> snapshots) {
        if (snapshots.isEmpty()) {
            return;
        }

        List<PlayStatsSnapshot> committed = List.copyOf(snapshots);
        mapper.upsert(committed);

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                acknowledge(committed);
            }
        });
    }

    private void acknowledge(List<PlayStatsSnapshot> snapshots) {
        for (PlayStatsSnapshot snapshot : snapshots) {
            try {
                store.ack(snapshot);
            } catch (RuntimeException exception) {
                // 已提交的数据保留在 MySQL；Redis 仍有 dirty，下一轮 GREATEST 重试。
                log.error("播放统计确认失败，保留 dirty：{}",
                        snapshot.member(), exception);
            }
        }
    }
}
