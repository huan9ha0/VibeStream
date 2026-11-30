package com.vibestream.video.service;

import com.vibestream.common.kafka.InvalidMessageException;
import com.vibestream.video.mapper.VideoLikeMapper;
import com.vibestream.video.mapper.VideoLikeRelationVersionMapper;
import com.vibestream.video.mapper.VideoLikeState;
import com.vibestream.video.mapper.videofeed.VideoMapper;
import com.vibestream.video.mapper.videolikecount.VideoLikeCountBucketMapper;
import com.vibestream.video.mapper.videolikecount.VideoLikeCountDelta;
import com.vibestream.video.mq.VideoLikeCommand;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@RequiredArgsConstructor
public class VideoLikeConsumeService {

    private final VideoLikeRelationVersionMapper versionMapper;
    private final VideoMapper videoMapper;
    private final VideoLikeMapper likeMapper;
    private final VideoLikeCountBucketMapper countBucketMapper;
    private final LikeDirtyNotifier dirtyNotifier;

    // 整批操作放在同一个 READ_COMMITTED 事务中。
    // 同一 user/video 固定原 Kafka 分区，DLT 重放也须回到原主题和分区；不能绕过消费路径独立改库。
    // 任意一步抛出 Exception，版本状态、点赞关系、计数修改全部回滚。
    //
    // 幂等不依赖操作日志：每条操作带全局递增 version，重复投递携带同一个 version，
    // 只要「版本 <= 已应用最高版本」就跳过，因此状态表每对关系一行即可。
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED, timeout = 30)
    public void consumeBatch(
            List<ConsumerRecord<String, VideoLikeCommand>> records
    ) {
        // 必须在读取 operationId、版本和任何写入之前检查消息。
        for (var record : records) {
            validateCommand(record);
        }

        // 批量查询哪些视频仍处于已发布状态，避免逐条查数据库。
        Set<Long> publishedIds = findPublishedVideoIds(records);

        // 只有已发布视频会继续处理。先按固定顺序锁住全部相关桶，包含最终状态不变的操作。
        List<ConsumerRecord<String, VideoLikeCommand>> activeRecords = records.stream()
                .filter(record -> publishedIds.contains(record.value().videoId()))
                .toList();
        List<VideoLikeCountDelta> bucketsToLock = activeRecords.stream()
                .map(record -> new VideoLikeCountDelta(
                        record.value().videoId(), record.partition(), 0L
                ))
                .distinct()
                .sorted(Comparator.comparing(VideoLikeCountDelta::videoId)
                        .thenComparing(VideoLikeCountDelta::partitionId))
                .toList();
        if (!bucketsToLock.isEmpty()) {
            // ON DUPLICATE KEY UPDATE 对已有桶取得排他锁，并持有至事务结束。
            countBucketMapper.ensureBuckets(bucketsToLock);
        }

        // 锁定后读取已应用的最高版本（主键定位，每对关系一行，与历史无关）。
        Map<RelationKey, Long> latestVersions = new HashMap<>();
        if (!activeRecords.isEmpty()) {
            List<VideoLikeCommand> commands = activeRecords.stream()
                    .map(ConsumerRecord::value)
                    .toList();
            for (var row : versionMapper.selectVersions(commands)) {
                latestVersions.put(new RelationKey(row.userId(), row.videoId()), row.version());
            }
        }

        // 本批通过版本判定的消息，以及需要写入状态表的最终版本。
        List<ConsumerRecord<String, VideoLikeCommand>> validRecords = new ArrayList<>();
        Map<RelationKey, VideoLikeRelationVersionMapper.Row> applied = new LinkedHashMap<>();

        for (var record : records) {
            var command = record.value();
            if (!publishedIds.contains(command.videoId())) {
                // 视频不存在或已删除：不修改关系与计数，也不推进版本状态。
                continue;
            }
            var relationKey = new RelationKey(command.userId(), command.videoId());
            Long latestVersion = latestVersions.get(relationKey);
            if (latestVersion != null && command.version() <= latestVersion) {
                // 旧命令（重放或乱序）：状态与计数都不能回退。
                continue;
            }
            validRecords.add(record);
            // 批内后续消息要与本批已接受的最新版本比较，保证按序生效。
            latestVersions.put(relationKey, command.version());
            applied.put(relationKey, new VideoLikeRelationVersionMapper.Row(
                    command.userId(), command.videoId(), command.version(), command.liked()));
        }

        // 批量读取原有点赞状态，再按消息顺序在内存中计算：
        // 1. 每条点赞关系最后应该是什么状态；
        // 2. 每个计数桶累计需要增加或减少多少。
        LikeChanges changes = calculateChanges(validRecords);

        if (!changes.toSave().isEmpty()) {
            likeMapper.upsertLikes(changes.toSave());
        }
        if (!changes.toDelete().isEmpty()) {
            likeMapper.deleteLikes(changes.toDelete());
        }
        if (!changes.deltas().isEmpty()) {
            // 批量累加变化值；dirty 由 delta 派生，汇总后随 delta 归零自动消除。
            countBucketMapper.addDeltas(changes.deltas());
            // 事务提交后通知汇总 worker（延迟队列，按视频去抖）。
            dirtyNotifier.afterCommit(changes.deltas().stream()
                    .map(VideoLikeCountDelta::videoId)
                    .distinct()
                    .toList());
        }

        if (!applied.isEmpty()) {
            // 只记录版本前进；并发或重投时较小版本不会覆盖较大版本。
            versionMapper.upsertVersions(new ArrayList<>(applied.values()));
        }

        // 方法正常结束后，由 Spring 提交数据库事务。
        // Kafka 消费进度的提交由外面的监听容器负责。
    }

    private void validateCommand(ConsumerRecord<String, VideoLikeCommand> record) {
        var command = record.value();
        if (command == null) {
            throw new InvalidMessageException("点赞消息不能为空");
        }
        if (command.userId() == null || command.userId() <= 0
                || command.videoId() == null || command.videoId() <= 0) {
            throw new InvalidMessageException("点赞消息的用户和视频编号必须大于 0");
        }
        if (command.liked() == null) {
            throw new InvalidMessageException("点赞消息必须明确指定 liked");
        }
        if (command.version() == null || command.version() <= 0) {
            throw new InvalidMessageException("点赞消息缺少有效版本");
        }
        String operationId = command.operationId();
        if (operationId == null || operationId.length() != 36) {
            throw new InvalidMessageException("点赞消息的操作编号必须是规范 UUID");
        }
        try {
            if (!UUID.fromString(operationId).toString().equals(operationId)) {
                throw new InvalidMessageException("点赞消息的操作编号必须是规范 UUID");
            }
        } catch (IllegalArgumentException exception) {
            throw new InvalidMessageException("点赞消息的操作编号必须是规范 UUID");
        }
        // 同一用户/视频必须使用相同 key，重放也不能破坏这个顺序边界。
        if (!(command.userId() + ":" + command.videoId()).equals(record.key())) {
            throw new InvalidMessageException("点赞消息的 key 与用户、视频编号不匹配");
        }
    }

    private Set<Long> findPublishedVideoIds(
            List<ConsumerRecord<String, VideoLikeCommand>> records
    ) {
        if (records.isEmpty()) {
            return Set.of();
        }

        List<Long> videoIds = records.stream()
                .map(record -> record.value().videoId())
                .distinct()
                .toList();

        return new HashSet<>(videoMapper.selectPublishedIds(videoIds));
    }

    private LikeChanges calculateChanges(
            List<ConsumerRecord<String, VideoLikeCommand>> records
    ) {
        if (records.isEmpty()) {
            return new LikeChanges(List.of(), List.of(), List.of());
        }

        var commands = records.stream()
                .map(ConsumerRecord::value)
                .toList();

        Set<RelationKey> likedRelations = new HashSet<>();

        // 查到记录就是已点赞；同一批消息的后续状态在内存中顺序更新。
        for (var relation : likeMapper.selectLikesForUpdate(commands)) {
            likedRelations.add(new RelationKey(
                    relation.getUserId(), relation.getVideoId()
            ));
        }

        Set<RelationKey> originallyLiked = Set.copyOf(likedRelations);
        Map<RelationKey, VideoLikeState> changed = new LinkedHashMap<>();
        Map<BucketKey, Long> deltas = new HashMap<>();

        // 保留消息顺序，逐条计算，但不逐条执行 SQL。
        for (var record : records) {
            var command = record.value();
            var key = new RelationKey(command.userId(), command.videoId());

            boolean oldLiked = likedRelations.contains(key);

            if (oldLiked == command.liked()) {
                continue;
            }

            if (command.liked()) {
                likedRelations.add(key);
            } else {
                likedRelations.remove(key);
            }
            var relation = new VideoLikeState();
            relation.setUserId(command.userId());
            relation.setVideoId(command.videoId());
            changed.put(key, relation);

            var bucket = new BucketKey(command.videoId(), record.partition());
            long delta = command.liked() ? 1L : -1L;
            deltas.merge(bucket, delta, Long::sum);
        }

        List<VideoLikeCountDelta> countChanges = deltas.entrySet().stream()
                .filter(entry -> entry.getValue() != 0)
                .map(entry -> new VideoLikeCountDelta(
                        entry.getKey().videoId(),
                        entry.getKey().partitionId(),
                        entry.getValue()
                ))
                .toList();

        List<VideoLikeState> toSave = new ArrayList<>();
        List<VideoLikeState> toDelete = new ArrayList<>();
        changed.forEach((key, relation) -> {
            if (likedRelations.contains(key)) {
                toSave.add(relation);
            } else if (originallyLiked.contains(key)) {
                toDelete.add(relation);
            }
        });

        return new LikeChanges(toSave, toDelete, countChanges);
    }

    private record RelationKey(Long userId, Long videoId) {
    }

    private record BucketKey(Long videoId, int partitionId) {
    }

    private record LikeChanges(
            List<VideoLikeState> toSave,
            List<VideoLikeState> toDelete,
            List<VideoLikeCountDelta> deltas
    ) {
    }
}
