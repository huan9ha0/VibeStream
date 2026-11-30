-- 点赞指令幂等与顺序判定的状态表：每个 (用户, 视频) 只保留已应用的最高版本。
--
-- 为什么要独立一张表：
-- 1. 取消点赞会删除 video_like 行，版本若跟着丢失，旧消息就可能被当成新操作重放；
-- 2. 原先用「操作日志 MAX(version)」判断，成本随日志历史行数线性增长，
--    而这里每对关系只有一行，查询是主键索引定位，与历史无关。
CREATE TABLE video_like_relation_version (
    user_id BIGINT NOT NULL,
    video_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    liked TINYINT NOT NULL COMMENT '该版本对应的目标状态：1 点赞、0 取消',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id, video_id),
    KEY idx_relation_version_video (video_id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='点赞关系已应用的最高版本；不随取消点赞删除';
