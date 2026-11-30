-- 计数桶：绝对值语义 → 增量语义。
--
-- 旧语义：bucket.like_count = 该桶的累计点赞数，汇总时重算 SUM(全部桶) 覆盖 video.like_count。
--         问题：必须一次拿全该视频所有桶，热点视频的桶长期被消费者锁住时会反复放弃。
-- 新语义：bucket.delta = 尚未汇总的净增量，汇总时 video.like_count += SUM(delta) 并清零。
--         好处：可部分推进（拿几个算几个），且 dirty 由 delta 派生，不会不一致。
--
-- 执行顺序很重要：必须先把 video.like_count 对齐到旧的绝对和，再把桶清零。

START TRANSACTION;

-- 1) 把展示计数对齐到分桶求和（吸收尚未汇总的旧 dirty 桶）。
UPDATE video v
JOIN (
    SELECT video_id, SUM(like_count) AS total
    FROM video_like_count_bucket
    GROUP BY video_id
) b ON b.video_id = v.id
SET v.like_count = b.total;

-- 2) 绝对值已全部反映到 video.like_count，清零后作为增量起点。
UPDATE video_like_count_bucket
SET like_count = 0;

COMMIT;

-- 3) 改为增量语义：重命名列、用生成列替代手写 dirty、重建索引。
ALTER TABLE video_like_count_bucket
    DROP KEY idx_dirty_video;

ALTER TABLE video_like_count_bucket
    CHANGE COLUMN like_count delta BIGINT NOT NULL DEFAULT 0
        COMMENT '尚未汇总到 video.like_count 的净增量，可正可负',
    DROP COLUMN dirty,
    ADD COLUMN dirty TINYINT AS (delta <> 0) STORED
        COMMENT '由 delta 派生，0 表示无需汇总',
    ADD KEY idx_dirty_video (dirty, video_id);

-- 校验：所有视频的展示计数都应等于点赞关系行数。
SELECT COUNT(*) AS count_mismatches
FROM video v
LEFT JOIN (SELECT video_id, COUNT(*) AS n FROM video_like GROUP BY video_id) r
       ON r.video_id = v.id
WHERE v.like_count <> COALESCE(r.n, 0);
