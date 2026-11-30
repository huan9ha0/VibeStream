-- 适用于已有 liked 字段、ck_video_like_liked 检查约束的 video_like 表。
-- 手动执行一次：先停止后端（包括消费者和汇总任务），执行成功后再启动新代码。
-- 执行前备份 video_like；MySQL 的 ALTER TABLE 会隐式提交，不能整体回滚。
-- 不要直接去掉 liked：必须先删除 liked=0 的记录，否则它们会变成有效点赞。
USE vibestream;

SELECT COUNT(*) AS active_likes_before
FROM video_like
WHERE liked = 1;

DELETE FROM video_like WHERE liked = 0;

ALTER TABLE video_like
    DROP CHECK ck_video_like_liked,
    DROP INDEX idx_video_like_list,
    DROP COLUMN liked,
    ADD INDEX idx_video_like_list (user_id, created_at, video_id),
    COMMENT = '视频点赞关系，取消时删除记录';

-- 迁移后有效点赞总数应与 active_likes_before 一致。
-- 旧 updated_at 字段保留；新代码不依赖它。
-- 不清空操作去重记录，不修改计数分桶或 video.like_count。
SELECT COUNT(*) AS active_likes_after FROM video_like;
SHOW CREATE TABLE video_like;
