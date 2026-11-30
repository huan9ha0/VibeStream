-- 点赞计数分桶（增量语义）+ 版本状态表。
--
-- 分桶：每行只存「尚未汇总到 video.like_count 的净增量」，dirty 由 delta 派生。
-- 状态表：每对 (user, video) 一行，保存已应用的最高版本；取消点赞不删除，避免版本丢失。
CREATE TABLE IF NOT EXISTS video_like_count_bucket (
    video_id BIGINT NOT NULL,
    partition_id INT NOT NULL,
    delta BIGINT NOT NULL DEFAULT 0 COMMENT '尚未汇总到 video.like_count 的净增量，可正可负',
    dirty TINYINT AS (delta <> 0) STORED COMMENT '由 delta 派生，0 表示无需汇总',
    PRIMARY KEY (video_id, partition_id),
    KEY idx_dirty_video (dirty, video_id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='点赞计数分桶，按 Kafka 分区打散写入';

CREATE TABLE IF NOT EXISTS video_like_relation_version (
    user_id BIGINT NOT NULL,
    video_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    liked TINYINT NOT NULL COMMENT '该版本对应的目标状态：1 点赞、0 取消',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id, video_id),
    KEY idx_relation_version_video (video_id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='点赞关系已应用的最高版本；不随取消点赞删除';
