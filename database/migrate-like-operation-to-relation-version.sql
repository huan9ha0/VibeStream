-- 一次性迁移：把操作日志的「每对关系最高 APPLIED 版本」搬迁到状态表，
-- 然后才能安全清空 video_like_operation。
--
-- 为什么要迁移而不是直接清空：状态表是版本判定的唯一依据。若从 0 开始，
-- Kafka/DLT 里残留的旧消息（version 可能小于历史已应用版本）会被当成新操作重放。
--
-- 执行顺序：1) 建表（create-video-like-relation-version.sql）→ 2) 本脚本 → 3) 清空日志表。

START TRANSACTION;

INSERT INTO video_like_relation_version (user_id, video_id, version, liked)
SELECT o.user_id, o.video_id, o.version, MAX(o.target_liked)
FROM video_like_operation o
JOIN (
    SELECT user_id, video_id, MAX(version) AS version
    FROM video_like_operation
    WHERE result_code = 'APPLIED'
    GROUP BY user_id, video_id
) m ON m.user_id = o.user_id AND m.video_id = o.video_id AND m.version = o.version
WHERE o.result_code = 'APPLIED'
GROUP BY o.user_id, o.video_id, o.version;

COMMIT;

-- 校验：两边的「关系数」应当一致（有点赞关系的都应有版本状态）。
SELECT
    (SELECT COUNT(*) FROM video_like) AS relations,
    (SELECT COUNT(*) FROM video_like_relation_version) AS states,
    (SELECT COUNT(*) FROM video_like l
       LEFT JOIN video_like_relation_version v
              ON v.user_id = l.user_id AND v.video_id = l.video_id
      WHERE v.user_id IS NULL) AS relations_without_state;
