-- VibeStream 第一版结构设计：8 张业务表。
-- 目标：MySQL 8.0.16+、InnoDB、默认 16 KB 页；使用前选择专用空数据库。
-- 本脚本未在数据库执行。不要在已有业务库重复执行，不包含删表或测试账号。
-- 不使用 IF NOT EXISTS 掩盖已有表结构差异。MySQL DDL 不能靠一次 ROLLBACK 撤销。
-- 应用连接也应使用 UTC；下面的会话设置仅作用于执行本脚本的连接。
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
    CONSTRAINT `fk_media_owner` FOREIGN KEY (`owner_id`) REFERENCES `app_user` (`id`),
    CONSTRAINT `ck_media_purpose` CHECK (`purpose` IN (1, 2, 3)),
    CONSTRAINT `ck_media_status` CHECK (`status` IN (0, 1, 2, 3, 4)),
    CONSTRAINT `ck_media_size` CHECK (`size_bytes` IS NULL OR `size_bytes` > 0),
    CONSTRAINT `ck_media_duration` CHECK (`duration_ms` IS NULL OR `duration_ms` > 0),
    CONSTRAINT `ck_media_dimensions` CHECK ((`width` IS NULL OR `width` > 0) AND (`height` IS NULL OR `height` > 0)),
    CONSTRAINT `ck_media_cleanup_attempts` CHECK (`cleanup_attempts` >= 0)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='媒体对象与文件生命周期';

-- 先建用户和文件表，再补头像引用，避免循环建表依赖。
ALTER TABLE `app_user`
    ADD CONSTRAINT `fk_user_avatar` FOREIGN KEY (`avatar_file_id`) REFERENCES `media_file` (`id`);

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
    CONSTRAINT `fk_video_author` FOREIGN KEY (`author_id`) REFERENCES `app_user` (`id`),
    CONSTRAINT `fk_video_file` FOREIGN KEY (`video_file_id`) REFERENCES `media_file` (`id`),
    CONSTRAINT `fk_video_cover` FOREIGN KEY (`cover_file_id`) REFERENCES `media_file` (`id`),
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
    KEY `idx_video_like_target` (`video_id`, `user_id`),
    CONSTRAINT `fk_video_like_user` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`),
    CONSTRAINT `fk_video_like_video` FOREIGN KEY (`video_id`) REFERENCES `video` (`id`)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='视频点赞关系，取消时删除记录';

CREATE TABLE `video_favorite` (
    `user_id` BIGINT NOT NULL,
    `video_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本次收藏时间',
    PRIMARY KEY (`user_id`, `video_id`),
    KEY `idx_video_favorite_list` (`user_id`, `created_at`, `video_id`),
    KEY `idx_video_favorite_target` (`video_id`, `user_id`),
    CONSTRAINT `fk_video_favorite_user` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`),
    CONSTRAINT `fk_video_favorite_video` FOREIGN KEY (`video_id`) REFERENCES `video` (`id`)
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
    CONSTRAINT `fk_comment_video` FOREIGN KEY (`video_id`) REFERENCES `video` (`id`),
    CONSTRAINT `fk_comment_author` FOREIGN KEY (`author_id`) REFERENCES `app_user` (`id`),
    CONSTRAINT `fk_comment_root` FOREIGN KEY (`root_comment_id`) REFERENCES `comment` (`id`),
    CONSTRAINT `fk_comment_reply_target` FOREIGN KEY (`reply_to_comment_id`) REFERENCES `comment` (`id`),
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
    KEY `idx_comment_like_target` (`comment_id`, `user_id`),
    CONSTRAINT `fk_comment_like_user` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`),
    CONSTRAINT `fk_comment_like_comment` FOREIGN KEY (`comment_id`) REFERENCES `comment` (`id`)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='评论点赞关系';

CREATE TABLE `user_follow` (
    `follower_id` BIGINT NOT NULL COMMENT '发起关注的用户',
    `followee_id` BIGINT NOT NULL COMMENT '被关注的用户',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`follower_id`, `followee_id`),
    KEY `idx_follow_following` (`follower_id`, `created_at`, `followee_id`),
    KEY `idx_follow_fans` (`followee_id`, `created_at`, `follower_id`),
    CONSTRAINT `fk_follow_follower` FOREIGN KEY (`follower_id`) REFERENCES `app_user` (`id`),
    CONSTRAINT `fk_follow_followee` FOREIGN KEY (`followee_id`) REFERENCES `app_user` (`id`),
    CONSTRAINT `ck_follow_not_self` CHECK (`follower_id` <> `followee_id`)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='单向关注关系，反向查询即粉丝';

-- 所有外键均使用默认限制行为，不执行级联物理删除。
-- 评论根/目标属于同一视频、文件所有权和用途、业务权限与发布状态，由应用校验。
-- 不通过触发器维护计数；应用事务负责关系变更与计数原子更新。
