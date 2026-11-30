-- 上传任务表。仓库此前只有 alter-upload-task-multipart.sql（增量列），
-- 基础 DDL 缺失，本文件按 mapper 中实际使用的列重建，供新环境初始化使用。
--
-- 注意：这是重建版本；如果生产库已有更严格的约束，以生产为准。
-- 幂等依赖 UNIQUE (user_id, request_id)：同一用户同一请求编号只能对应一个任务。
CREATE TABLE IF NOT EXISTS video_upload_task (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '客户端幂等编号',
    file_name VARCHAR(255) NOT NULL,
    expected_size BIGINT NOT NULL COMMENT '客户端声明的字节数，提交时与对象实际大小比对',
    bucket VARCHAR(128) NOT NULL,
    object_key VARCHAR(512) NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'UPLOADING'
        COMMENT 'UPLOADING/QUEUED/PROCESSING/READY/PUBLISHED/FAILED/EXPIRED/CANCELLED',
    upload_mode VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'SINGLE'
        COMMENT 'SINGLE 普通上传，MULTIPART 分片上传',
    multipart_upload_id VARCHAR(2048) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '对象存储的分片上传编号，仅服务端使用',
    part_size_bytes INT NULL COMMENT '创建任务时确定的固定分片大小',
    source_etag VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '合并/上传完成后的对象 ETag，提交前必须非空',
    caption VARCHAR(300) NULL COMMENT '投稿文案；非空表示已提交处理',
    video_file_id BIGINT NULL,
    cover_file_id BIGINT NULL,
    video_id BIGINT NULL,
    error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    state_version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁：领取/发布/失败都要求版本匹配',
    lease_until DATETIME(3) NULL COMMENT '处理租约；过期视为执行者已死亡，可被重新领取',
    next_attempt_at DATETIME(3) NULL COMMENT '重试排队时间',
    expires_at DATETIME(3) NULL COMMENT '上传/处理期限；发布后置空',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_upload_task_request (user_id, request_id),
    KEY idx_upload_task_queued (status, next_attempt_at),
    KEY idx_upload_task_lease (status, lease_until),
    KEY idx_upload_task_expiry (status, expires_at),
    CONSTRAINT ck_upload_task_status CHECK (status IN
        ('UPLOADING','QUEUED','PROCESSING','READY','PUBLISHED','FAILED','EXPIRED','CANCELLED')),
    CONSTRAINT ck_upload_task_mode CHECK (upload_mode IN ('SINGLE','MULTIPART')),
    CONSTRAINT ck_upload_task_parts CHECK (
        (upload_mode = 'SINGLE' AND multipart_upload_id IS NULL AND part_size_bytes IS NULL)
        OR (upload_mode = 'MULTIPART' AND part_size_bytes IS NOT NULL AND part_size_bytes >= 5242880)
    )
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='视频上传任务与后台处理队列';
