package com.vibestream.video.service;

import com.vibestream.common.kafka.InvalidMessageException;
import com.vibestream.video.entity.VideoLikeOperation;
import com.vibestream.video.mapper.VideoLikeMapper;
import com.vibestream.video.mapper.VideoLikeOperationMapper;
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

    private final VideoLikeOperationMapper operationMapper;
    private final VideoMapper videoMapper;
    private final VideoLikeMapper likeMapper;
    private final VideoLikeCountBucketMapper countBucketMapper;

    // 整批操作放在同一个 READ_COMMITTED 事务中。
    // 同一 user/video 固定原 Kafka 分区，DLT 重放也须回到原主题和分区；不能绕过消费路径独立改库。
    // 任意一步抛出 Exception，操作记录、点赞关系、计数修改全部回滚。
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED, timeout = 30)
    public void consumeBatch(
            // Kafka 拉取的一批消息，包含点赞命令和分区等信息。
            List<ConsumerRecord<String, VideoLikeCommand>> records
    ) {
        // 必须在读取 operationId、去重查询和任何写入之前检查消息。
        for (var record : records) {
            validateCommand(record);
        }

        // 排除数据库已经处理过的操作，以及本批消息内部的重复操作。
        var pending = filterUnprocessed(records);

        // 没有新操作需要处理，直接结束。
        if (pending.isEmpty()) {
            return;
        }

        // 批量查询哪些视频仍处于已发布状态，避免逐条查数据库。
        Set<Long> publishedIds = findPublishedVideoIds(pending);

        // 只有已发布视频会继续处理。先按固定顺序锁住全部相关桶，包含最终状态不变的操作。
        List<ConsumerRecord<String, VideoLikeCommand>> activeRecords = pending.stream()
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

        // 锁定后读取已应用的最高版本，供本批按顺序过滤旧操作。
        Map<RelationKey, Long> latestVersions = new HashMap<>();
        if (!activeRecords.isEmpty()) {
            List<VideoLikeCommand> commands = activeRecords.stream()
                    .map(ConsumerRecord::value)
                    .toList();
            for (var latest : operationMapper.selectLatestVersions(commands)) {
                latestVersions.put(
                        new RelationKey(latest.getUserId(), latest.getVideoId()),
                        latest.getVersion()
                );
            }
        }

        // 保存每个操作的处理结果，用于后续去重。
        List<VideoLikeOperation> operations = new ArrayList<>();

        // 只保留视频有效的消息，后面才会修改它们的点赞关系和计数。
        List<ConsumerRecord<String, VideoLikeCommand>> validRecords =
                new ArrayList<>();

        for (var record : pending) {
            // 从 Kafka 消息中取出业务命令。
            var command = record.value();

            // 判断目标视频是否在刚才查出的已发布视频集合中。
            boolean published = publishedIds.contains(command.videoId());
            var relationKey = new RelationKey(command.userId(), command.videoId());
            Long latestVersion = latestVersions.get(relationKey);
            boolean stale = published && latestVersion != null
                    && command.version() <= latestVersion;

            // 为这个操作生成一条处理结果记录。
            var operation = new VideoLikeOperation();
            operation.setUserId(command.userId());
            operation.setOperationId(command.operationId());
            operation.setVideoId(command.videoId());
            operation.setVersion(command.version());

            // 记录用户希望达到的状态：true 点赞，false 取消点赞。
            operation.setTargetLiked(command.liked());

            // 视频有效则准备执行；不存在或已删除则记录失败结果。
            // APPLIED 只有在整个事务提交成功后才会真正生效。
            operation.setResultCode(!published ? "VIDEO_NOT_FOUND"
                    : stale ? "IGNORED_STALE" : "APPLIED");
            operations.add(operation);

            // 旧版本和无效视频只保存结果，不再修改点赞关系和计数。
            if (published && !stale) {
                validRecords.add(record);
                latestVersions.put(relationKey, command.version());
            }
        }

        // 一次 SQL 保存本批操作结果。
        // 如果其他消费者已经写入相同操作编号，唯一约束会使本次插入报错，
        // 异常向外抛出，当前事务回滚，避免重复执行后面的计数修改。
        // 此时尚未提交，后面的任意步骤失败，这些记录也会一起回滚。
        operationMapper.insertBatch(operations);

        // 批量读取原有点赞状态，再按消息顺序在内存中计算：
        // 1. 每条点赞关系最后应该是什么状态；
        // 2. 每个计数桶累计需要增加或减少多少。
        // 这个方法计算结果，不执行数据库写入。
        LikeChanges changes = calculateChanges(validRecords);

        // 只保存最终仍点赞的关系；取消点赞直接删除记录。
        if (!changes.toSave().isEmpty()) {
            likeMapper.upsertLikes(changes.toSave());
        }
        if (!changes.toDelete().isEmpty()) {
            likeMapper.deleteLikes(changes.toDelete());
        }

        // 有计数变化时，再更新分桶。
        // 合并后变化为 0 的桶已经被过滤，不需要更新。
        if (!changes.deltas().isEmpty()) {
            // 批量累加变化值，并标记 dirty=1，
            // 供后续汇总任务更新 video 表中的总点赞数。
            countBucketMapper.addDeltas(changes.deltas());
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

    private List<ConsumerRecord<String, VideoLikeCommand>> filterUnprocessed(
            List<ConsumerRecord<String, VideoLikeCommand>> records
    ) {
        if (records.isEmpty()) {
            return List.of();
        }

        List<String> operationIds = records.stream()
                .map(record -> record.value().operationId())
                .distinct()
                .toList();

        // 数据库已处理的编号和本批已出现的编号共用一个集合。
        Set<String> seen = new HashSet<>(
                operationMapper.selectProcessedIds(operationIds)
        );

        List<ConsumerRecord<String, VideoLikeCommand>> pending =
                new ArrayList<>();

        for (var record : records) {
            if (seen.add(record.value().operationId())) {
                pending.add(record);
            }
        }

        return pending;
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
