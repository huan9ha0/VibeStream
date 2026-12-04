-- VibeStream 当前数据库结构：用于 MySQL 8 的全新空库，不用于升级已有数据。
-- Docker Compose 首次初始化时会选中 MYSQL_DATABASE，无需在这里指定库名。

SET NAMES utf8mb4;
SET SESSION time_zone = '+00:00';

CREATE TABLE `app_user` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '用户ID',
    `username` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL COMMENT '登录账号，应用规范化为小写，4至32位字母数字下划线',
    `password_hash` VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'BCrypt密码哈希，不是明文密码',
    `nickname` VARCHAR(20) NOT NULL COMMENT '昵称，允许重名',
    `bio` VARCHAR(100) NOT NULL DEFAULT '' COMMENT '个人简介',
    `avatar_file_id` BIGINT NULL COMMENT '头像文件ID，空值表示默认头像',
    `status` TINYINT NOT NULL DEFAULT 0 COMMENT '0正常 1停用',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_username` (`username`),
    KEY `idx_user_avatar` (`avatar_file_id`),
    CONSTRAINT `ck_user_status` CHECK (`status` IN (0, 1)),
    CONSTRAINT `ck_user_username_length` CHECK (CHAR_LENGTH(`username`) BETWEEN 4 AND 32),
    CONSTRAINT `ck_user_nickname` CHECK (CHAR_LENGTH(TRIM(`nickname`)) > 0)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户与个人资料';

CREATE TABLE `media_file` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '媒体文件ID',
    `owner_id` BIGINT NOT NULL COMMENT '上传者用户ID',
    `purpose` TINYINT NOT NULL COMMENT '1视频 2封面 3头像',
    `bucket` VARCHAR(63) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '私有桶名',
    `object_key` VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '后端生成的ASCII对象标识，大小写敏感',
    `original_name` VARCHAR(255) NOT NULL COMMENT '原始文件名，仅展示，不用作对象路径',
    `content_type` VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '后端确认的类型，上传中可为空',
    `size_bytes` BIGINT NULL COMMENT '后端确认的大小，上传中可为空',
    `duration_ms` BIGINT NULL COMMENT '视频时长毫秒，图片为空',
    `width` INT NULL COMMENT '像素宽度',
    `height` INT NULL COMMENT '像素高度',
    `status` TINYINT NOT NULL DEFAULT 0 COMMENT '0上传中 1就绪 2已关联 3待清理 4已清理',
    `expires_at` DATETIME(3) NULL COMMENT '上传中或未关联文件的过期清理期限，业务必须设置',
    `next_cleanup_at` DATETIME(3) NULL COMMENT '待清理记录的下次执行时间',
    `cleanup_attempts` INT NOT NULL DEFAULT 0 COMMENT '清理尝试次数',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_media_object` (`bucket`, `object_key`),
    KEY `idx_media_owner` (`owner_id`),
    KEY `idx_media_expiry` (`status`, `expires_at`, `id`),
    KEY `idx_media_cleanup` (`status`, `next_cleanup_at`, `id`),
    CONSTRAINT `ck_media_purpose` CHECK (`purpose` IN (1, 2, 3)),
    CONSTRAINT `ck_media_status` CHECK (`status` IN (0, 1, 2, 3, 4)),
    CONSTRAINT `ck_media_size` CHECK (`size_bytes` IS NULL OR `size_bytes` > 0),
    CONSTRAINT `ck_media_duration` CHECK (`duration_ms` IS NULL OR `duration_ms` > 0),
    CONSTRAINT `ck_media_dimensions` CHECK ((`width` IS NULL OR `width` > 0) AND (`height` IS NULL OR `height` > 0)),
    CONSTRAINT `ck_media_cleanup_attempts` CHECK (`cleanup_attempts` >= 0)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='媒体对象与文件生命周期';

CREATE TABLE `video` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '作品ID',
    `author_id` BIGINT NOT NULL COMMENT '作者ID',
    `video_file_id` BIGINT NOT NULL COMMENT '已校验的视频文件ID，每份文件只能发布一次',
    `cover_file_id` BIGINT NULL COMMENT '封面文件ID，空值显示默认封面',
    `caption` VARCHAR(300) NOT NULL COMMENT '作品文案',
    `status` TINYINT NOT NULL DEFAULT 0 COMMENT '0已发布 1已删除',
    `like_count` BIGINT NOT NULL DEFAULT 0 COMMENT '有效点赞数',
    `favorite_count` BIGINT NOT NULL DEFAULT 0 COMMENT '有效收藏数',
    `comment_count` BIGINT NOT NULL DEFAULT 0 COMMENT '正常一级评论和回复总数',
    `published_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    `deleted_at` DATETIME(3) NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_video_file` (`video_file_id`),
    KEY `idx_video_author` (`author_id`, `status`, `published_at`, `id`),
    KEY `idx_video_feed` (`status`, `published_at`, `id`),
    KEY `idx_video_cover` (`cover_file_id`),
    CONSTRAINT `ck_video_status` CHECK (`status` IN (0, 1)),
    CONSTRAINT `ck_video_counts` CHECK (`like_count` >= 0 AND `favorite_count` >= 0 AND `comment_count` >= 0),
    CONSTRAINT `ck_video_caption` CHECK (CHAR_LENGTH(TRIM(`caption`)) > 0),
    CONSTRAINT `ck_video_deleted_at` CHECK ((`status` = 0 AND `deleted_at` IS NULL) OR (`status` = 1 AND `deleted_at` IS NOT NULL))
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='视频作品';

CREATE TABLE `video_like` (
    `user_id` BIGINT NOT NULL,
    `video_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本次点赞时间',
    PRIMARY KEY (`user_id`, `video_id`),
    KEY `idx_video_like_list` (`user_id`, `created_at`, `video_id`),
    KEY `idx_video_like_target` (`video_id`, `user_id`)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='视频点赞关系，取消时删除记录';

CREATE TABLE `video_favorite` (
    `user_id` BIGINT NOT NULL,
    `video_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本次收藏时间',
    PRIMARY KEY (`user_id`, `video_id`),
    KEY `idx_video_favorite_list` (`user_id`, `created_at`, `video_id`),
    KEY `idx_video_favorite_target` (`video_id`, `user_id`)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='视频收藏关系，仅本人可查';

CREATE TABLE `comment` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `video_id` BIGINT NOT NULL COMMENT '所属视频ID',
    `author_id` BIGINT NOT NULL COMMENT '评论作者ID',
    `root_comment_id` BIGINT NULL COMMENT '一级评论为空，回复指向所属一级评论',
    `reply_to_comment_id` BIGINT NULL COMMENT '实际回复目标，一级评论为空',
    `content` VARCHAR(300) NOT NULL COMMENT '纯文本正文，删除时清空',
    `like_count` BIGINT NOT NULL DEFAULT 0,
    `status` TINYINT NOT NULL DEFAULT 0 COMMENT '0正常 1已删除',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    `deleted_at` DATETIME(3) NULL,
    PRIMARY KEY (`id`),
    KEY `idx_comment_latest` (`video_id`, `root_comment_id`, `status`, `created_at`, `id`),
    KEY `idx_comment_hot` (`video_id`, `root_comment_id`, `status`, `like_count`, `created_at`, `id`),
    KEY `idx_comment_replies` (`root_comment_id`, `status`, `created_at`, `id`),
    KEY `idx_comment_author` (`author_id`),
    KEY `idx_comment_reply_target` (`reply_to_comment_id`),
    CONSTRAINT `ck_comment_status` CHECK (`status` IN (0, 1)),
    CONSTRAINT `ck_comment_likes` CHECK (`like_count` >= 0),
    CONSTRAINT `ck_comment_content` CHECK ((`status` = 0 AND CHAR_LENGTH(TRIM(`content`)) > 0) OR (`status` = 1 AND CHAR_LENGTH(`content`) = 0)),
    CONSTRAINT `ck_comment_deleted_at` CHECK ((`status` = 0 AND `deleted_at` IS NULL) OR (`status` = 1 AND `deleted_at` IS NOT NULL))
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='一级评论和两层回复';

CREATE TABLE `comment_like` (
    `user_id` BIGINT NOT NULL,
    `comment_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`user_id`, `comment_id`),
    KEY `idx_comment_like_target` (`comment_id`, `user_id`)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='评论点赞关系';

CREATE TABLE `user_follow` (
    `follower_id` BIGINT NOT NULL COMMENT '发起关注的用户',
    `followee_id` BIGINT NOT NULL COMMENT '被关注的用户',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`follower_id`, `followee_id`),
    KEY `idx_follow_following` (`follower_id`, `created_at`, `followee_id`),
    KEY `idx_follow_fans` (`followee_id`, `created_at`, `follower_id`),
    CONSTRAINT `ck_follow_not_self` CHECK (`follower_id` <> `followee_id`)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='单向关注关系，反向查询即粉丝';

CREATE TABLE video_economy_task (
    video_id BIGINT NOT NULL PRIMARY KEY,
    status VARCHAR(12) NOT NULL DEFAULT 'QUEUED',
    attempts INT NOT NULL DEFAULT 0,
    available_at DATETIME(3) NULL DEFAULT CURRENT_TIMESTAMP(3),
    file_id BIGINT NULL,
    KEY idx_economy_due (available_at, video_id),
    CHECK (status IN ('QUEUED','RUNNING','READY','SKIPPED','FAILED')),
    CHECK ((status = 'READY') = (file_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 禁止物理外键，所有表间引用统一使用逻辑关联，保留关联字段与查询索引。
-- 引用对象是否存在、评论根/目标是否属于同一视频、文件所有权和用途、业务权限与发布状态，由应用校验。
-- 关联写入与目标删除通过应用事务及统一的锁定/状态检查协调，不能只在事务外查询一次。
-- 不通过触发器维护计数；应用事务负责关系变更与计数原子更新。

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

-- 上传任务表：包含分片上传、后台处理租约和请求链路追踪。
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
    trace_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '创建任务时的 requestId，用于日志串联',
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

-- 通知两张表：通知本身和用户的已读状态。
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
