CREATE TABLE `video_play_daily` (
    `play_date` DATE NOT NULL COMMENT '北京时间自然日',
    `video_id` BIGINT NOT NULL COMMENT '作品ID',
    `play_count` BIGINT NOT NULL DEFAULT 0 COMMENT '累计播放次数PV，Redis绝对值合并',
    `viewer_count` BIGINT NOT NULL DEFAULT 0 COMMENT '累计去重观众UV，HyperLogLog估算',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`play_date`, `video_id`),
    KEY `idx_video_play_daily_video` (`video_id`, `play_date`),
    CONSTRAINT `ck_video_play_daily_counts` CHECK (`play_count` >= 0 AND `viewer_count` >= 0)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='视频每日播放统计，按北京时间自然日';
