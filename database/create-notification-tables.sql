-- 通知两张表（见 design/submission-notifications.md）。仓库此前只在设计文档中描述，
-- 没有建表脚本；本文件按 mapper 实际使用的列重建，供新环境初始化。
--
-- notification_state：每用户一行，分配通知序号并记录已读位置（不 COUNT 通知表）。
-- notification：以 (user_id, seq) 唯一定位；source_key 是业务防重键（含结果轮次）。
CREATE TABLE IF NOT EXISTS notification_state (
    user_id BIGINT NOT NULL,
    last_seq BIGINT NOT NULL DEFAULT 0 COMMENT '已分配的最大通知序号',
    read_seq BIGINT NOT NULL DEFAULT 0 COMMENT '已读位置；hasUnread = last_seq > read_seq',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='用户通知序号与已读位置';

CREATE TABLE IF NOT EXISTS notification (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    seq BIGINT NOT NULL COMMENT '用户维度递增序号',
    type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_key VARCHAR(160) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL
        COMMENT '业务防重键，包含结果轮次',
    task_id BIGINT NULL,
    video_id BIGINT NULL,
    error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_notification_user_seq (user_id, seq),
    UNIQUE KEY uk_notification_source (user_id, source_key),
    KEY idx_notification_user_seq (user_id, seq)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='站内通知';
