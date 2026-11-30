-- Supplement schema.sql in a NEW, dedicated loadtest database only.
-- 版本状态表：替代原先的 video_like_operation 日志表做幂等与顺序判定。
CREATE TABLE video_like_relation_version (
    user_id BIGINT NOT NULL,
    video_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    liked TINYINT NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id, video_id),
    KEY idx_relation_version_video (video_id)
) ENGINE=InnoDB;

CREATE TABLE video_like_count_bucket (
    video_id BIGINT NOT NULL,
    partition_id INT NOT NULL,
    delta BIGINT NOT NULL DEFAULT 0 COMMENT '尚未汇总到 video.like_count 的净增量，可正可负',
    dirty TINYINT AS (delta <> 0) STORED COMMENT '由 delta 派生，0 表示无需汇总',
    PRIMARY KEY (video_id, partition_id),
    KEY idx_dirty_video (dirty, video_id)
) ENGINE=InnoDB;

-- Dedicated read-only monitoring account; isolated local test environment.
CREATE USER 'exporter'@'%' IDENTIFIED BY 'loadtest-metrics-only' WITH MAX_USER_CONNECTIONS 3;
GRANT PROCESS, REPLICATION CLIENT, SELECT ON *.* TO 'exporter'@'%';

-- 上传任务表（原仓库缺失基础 DDL，见 database/create-video-upload-task.sql）
-- 由 loadtest prepare 阶段单独执行，不放这里避免重复。
