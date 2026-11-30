package com.vibestream.video.mapper.videolikecount;

import org.apache.ibatis.annotations.*;

import java.util.List;

/**
 * 计数桶：每行只保存「尚未汇总到 video.like_count 的净增量」，汇总后清零。
 *
 * <p>为什么用增量而不是绝对值：绝对值必须一次拿全该视频的所有桶才能求和，热点视频的桶
 * 长期被消费者锁住，汇总会反复放弃；增量可加可部分推进，拿几个算几个，剩下的下一轮再加。
 *
 * <p>dirty 是由 delta 派生的生成列，因此不存在「有增量但没标记」的不一致。
 */
@Mapper
public interface VideoLikeCountBucketMapper {

    /** 建立桶行并对其加排他锁（dirty 为生成列，不参与写入）。 */
    @Insert("""
            <script>
            INSERT INTO video_like_count_bucket (
                video_id, partition_id, delta
            )
            VALUES
            <foreach collection="deltas" item="item" separator=",">
                (#{item.videoId}, #{item.partitionId}, 0)
            </foreach>
            ON DUPLICATE KEY UPDATE
                video_id = video_like_count_bucket.video_id
            </script>
            """)
    int ensureBuckets(
            @Param("deltas") List<VideoLikeCountDelta> deltas
    );

    /** 累加未汇总增量；dirty 由 delta 自动派生。 */
    @Update("""
            <script>
            UPDATE video_like_count_bucket AS bucket
            JOIN (
                VALUES
                <foreach collection="deltas" item="item" separator=",">
                    ROW(#{item.videoId}, #{item.partitionId}, #{item.delta})
                </foreach>
            ) AS changes(video_id, partition_id, delta)
                ON bucket.video_id = changes.video_id
                AND bucket.partition_id = changes.partition_id
            SET
                bucket.delta = bucket.delta + changes.delta
            </script>
            """)
    int addDeltas(
            @Param("deltas") List<VideoLikeCountDelta> deltas
    );

    @Select("""
        SELECT DISTINCT video_id
        FROM video_like_count_bucket
        WHERE dirty = 1
          AND video_id > #{afterVideoId}
        ORDER BY video_id
        LIMIT 100
        """)
    List<Long> selectDirtyVideoIds(
            @Param("afterVideoId") Long afterVideoId
    );

    /**
     * 读取该视频待汇总的桶并加锁。SKIP LOCKED 不阻塞消费者写入；
     * 因为增量可以分轮累加，拿不全不会算出错误总数。
     */
    @Select("""
        SELECT
            video_id AS videoId,
            partition_id AS partitionId,
            delta,
            dirty
        FROM video_like_count_bucket
        WHERE video_id = #{videoId}
          AND dirty = 1
        ORDER BY partition_id
        FOR UPDATE SKIP LOCKED
        """)
    List<VideoLikeCountBucket> selectBucketsForUpdate(
            @Param("videoId") Long videoId
    );

    /** 清零本轮已汇总的桶（delta 归零后 dirty 自动变 0）。 */
    @Update("""
        <script>
        UPDATE video_like_count_bucket
        SET delta = 0
        WHERE video_id = #{videoId}
          AND partition_id IN
        <foreach collection="partitionIds" item="partitionId"
                 open="(" separator="," close=")">
            #{partitionId}
        </foreach>
        </script>
        """)
    int clearDeltas(
            @Param("videoId") Long videoId,
            @Param("partitionIds") List<Integer> partitionIds
    );
}
