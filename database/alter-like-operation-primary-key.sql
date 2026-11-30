-- 适用于已经建好 video_like_operation 的数据库，手动执行一次。
-- 先检查全局重复编号；如果有结果，先确认记录来源，不要直接删除记录。
SELECT operation_id, COUNT(*) AS duplicate_count
FROM vibestream.video_like_operation
GROUP BY operation_id
HAVING COUNT(*) > 1;

-- 上面的查询无结果后执行。保留 user_id 等业务字段，只调整主键。
ALTER TABLE vibestream.video_like_operation
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (operation_id);
