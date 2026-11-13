package com.vibestream.video.playstats;

import com.vibestream.video.playstats.PlayStatsMapper.Snapshot;

import com.vibestream.video.playstats.PlayStatsRedisStore.DirtyMember;

import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.video.exception.VideoNotFoundException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 播放统计的可信内部入口。
 *
 * <p>record() 只写 Redis，不产生数据库调用；定时任务按 dirty ZSET 的顺序
 * 分批提交累计值，每批最多 {@value #BATCH_SIZE} 个 date:videoId。</p>
 */
@Slf4j
@Service
public class PlayStatsService {
    static final java.time.ZoneId BEIJING = java.time.ZoneId.of("Asia/Shanghai");
    static final int RETENTION_DAYS = 8;

    static LocalDate dateOf(Instant instant) {
        return instant.atZone(BEIJING).toLocalDate();
    }

    static Instant retentionDeadline(LocalDate date) {
        return date.plusDays(1L + RETENTION_DAYS).atStartOfDay(BEIJING).toInstant();
    }


    private static final int BATCH_SIZE = 100;
    private static final int MAX_BATCHES_PER_RUN = 5;
    private static final Duration MAX_FUTURE_SKEW = Duration.ofMinutes(5);

    /**
     * 稳定的观众标识必须带小写类型前缀，例如 user:123、device:<id>。
     */
    private static final Pattern VIEWER_ID = Pattern.compile(
            "[a-z][a-z0-9_-]{0,15}:[!-~]{1,128}"
    );

    private final PlayStatsRedisStore store;
    private final PlayRanking ranking;
    private final PlayStatsMapper mapper;
    private final TransactionTemplate transactions;
    private final Cache<Long, Boolean> published = Caffeine.newBuilder()
            .maximumSize(10000).expireAfterWrite(Duration.ofSeconds(30)).build();

    public PlayStatsService(PlayStatsRedisStore store, PlayStatsMapper mapper, PlatformTransactionManager manager,
                            PlayRanking ranking) {
        this.store = store;
        this.ranking = ranking;
        this.mapper = mapper;
        this.transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void report(long videoId, String viewerId) {
        if (videoId <= 0) throw new InvalidArgumentException("视频ID必须大于0");
        Instant acceptedAt = Instant.now();
        if (!published.get(videoId, mapper::published)) throw new VideoNotFoundException();
        record(videoId, viewerId, acceptedAt);
    }

    /**
     * 记录一次有效播放。调用方必须已经校验视频存在且可播放。
     *
     * @param videoId    有效的视频 ID
     * @param viewerId   稳定的带前缀观众标识
     * @param acceptedAt 播放被接受的时间，用于计算北京时间自然日
     */
    public void record(long videoId, String viewerId, Instant acceptedAt) {
        if (videoId <= 0) {
            throw new InvalidArgumentException("视频ID必须大于0");
        }

        if (viewerId == null || !VIEWER_ID.matcher(viewerId).matches()) {
            throw new InvalidArgumentException("观众标识必须带稳定前缀");
        }

        if (acceptedAt == null) {
            throw new InvalidArgumentException("播放时间不能为空");
        }

        Instant now = Instant.now();
        LocalDate playDate = dateOf(acceptedAt);
        LocalDate today = dateOf(now);

        if (playDate.isAfter(today)) {
            throw new InvalidArgumentException("播放日期不能晚于北京时间今天");
        }

        if (acceptedAt.isAfter(now.plus(MAX_FUTURE_SKEW))) {
            throw new InvalidArgumentException("播放时间不能晚于当前时间");
        }

        if (!now.isBefore(retentionDeadline(playDate))) {
            throw new InvalidArgumentException("播放日期已超出支持窗口");
        }

        store.record(playDate, videoId, viewerId, now.toEpochMilli());
        if (playDate.equals(today)) {
            try {
                ranking.count(playDate, videoId);
            } catch (org.springframework.dao.DataAccessException failure) {
                log.debug("播放已统计，本次榜单更新失败 videoId={}", videoId, failure);
            }
        }
    }

    /**
     * 处理一轮 dirty 统计，返回本轮提交的快照数量。
     */
    public int flushOnce() {
        List<DirtyMember> members = store.dirtyMembers(BATCH_SIZE);

        if (members.isEmpty()) {
            return 0;
        }

        List<Snapshot> snapshots = new ArrayList<>(members.size());

        for (DirtyMember member : members) {
            try {
                snapshots.add(store.snapshot(member));
            } catch (RuntimeException exception) {
                // 单个快照失败不影响其余成员；dirty 保留到下一轮。
                log.warn("播放统计快照读取失败，保留 dirty：{}",
                        member.member(), exception);
            }
        }

        if (snapshots.isEmpty()) {
            return 0;
        }

        transactions.executeWithoutResult(tx -> mapper.upsert(snapshots));
        for (var snapshot : snapshots) {
            try {
                store.ack(snapshot);
            } catch (RuntimeException failure) {
                log.warn("播放统计已提交，Redis 确认将在下一轮重试：{}", snapshot.member(), failure);
            }
        }
        return snapshots.size();
    }

    @Scheduled(fixedDelay = 5000, initialDelay = 10000)
    public void flushDirty() {
        try {
            for (int batch = 0; batch < MAX_BATCHES_PER_RUN; batch++) {
                int flushed = flushOnce();

                if (flushed < BATCH_SIZE) {
                    return;
                }
            }
        } catch (Exception exception) {
            // 数据库失败时不会 ack；dirty 与 Redis 绝对值都保留，等待下一轮。
            log.error("播放统计刷新失败，保留 dirty 等待重试", exception);
        }
    }
}
