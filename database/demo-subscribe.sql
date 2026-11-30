-- 本机演示数据：先把 subscribe.mp4 上传到 vibestream-media 桶根目录。
-- 可以重复执行；复用已有记录，并修正手工插入留下的作者 ID 为 0 的记录。
USE vibestream;
SET NAMES utf8mb4;
SET SESSION time_zone = '+00:00';

START TRANSACTION;

-- 随机密码的 BCrypt 哈希，仅用于演示，不提供登录密码。
INSERT INTO app_user (username, password_hash, nickname, bio, status)
SELECT
    'demo_creator',
    '$2b$12$EsKoCUntssQfZDx1VIoSNuvQ8efKR1kKTxKWb/H6djiYW7p7rIk0a',
    '演示作者', '这是我的第一条视频', 0
WHERE NOT EXISTS (
    SELECT 1 FROM app_user WHERE username = 'demo_creator'
);

SET @demo_author_id = (
    SELECT id FROM app_user WHERE username = 'demo_creator'
);

INSERT INTO media_file (
    owner_id, purpose, bucket, object_key, original_name, content_type,
    size_bytes, duration_ms, width, height, status
)
SELECT
    @demo_author_id, 1, 'vibestream-media', 'subscribe.mp4',
    'subscribe.mp4', 'video/mp4', 158236, 6038, 1920, 1080, 2
WHERE NOT EXISTS (
    SELECT 1 FROM media_file
    WHERE bucket = 'vibestream-media' AND object_key = 'subscribe.mp4'
);

UPDATE media_file
SET owner_id = @demo_author_id
WHERE bucket = 'vibestream-media' AND object_key = 'subscribe.mp4'
    AND owner_id = 0 AND purpose = 1 AND status = 2;

SET @demo_file_id = (
    SELECT id FROM media_file
    WHERE bucket = 'vibestream-media' AND object_key = 'subscribe.mp4'
        AND owner_id = @demo_author_id AND purpose = 1 AND status = 2
);

INSERT INTO video (author_id, video_file_id, caption, status)
SELECT @demo_author_id, @demo_file_id, 'VibeStream 的第一条视频', 0
WHERE @demo_file_id IS NOT NULL
    AND NOT EXISTS (
        SELECT 1 FROM video WHERE video_file_id = @demo_file_id
    );

UPDATE video
SET author_id = @demo_author_id, caption = 'VibeStream 的第一条视频'
WHERE video_file_id = @demo_file_id AND author_id = 0 AND status = 0;

COMMIT;
