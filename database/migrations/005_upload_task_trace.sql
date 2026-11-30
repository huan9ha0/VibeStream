-- 上传任务记录发起请求的 requestId，后台处理日志沿用它，实现「一次请求 → 后台任务」的日志串联。
ALTER TABLE video_upload_task
    ADD COLUMN trace_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '创建任务时的 requestId，用于日志串联';
