SET NAMES utf8mb4;

-- 在已有 video_upload_task 上执行一次，原有任务默认为普通上传。
ALTER TABLE video_upload_task
    ADD COLUMN upload_mode VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'SINGLE' COMMENT 'SINGLE普通上传 MULTIPART分片上传',
    ADD COLUMN multipart_upload_id VARCHAR(2048) CHARACTER SET ascii COLLATE ascii_bin
        NULL COMMENT 'RustFS分片上传编号，仅服务端使用',
    ADD COLUMN part_size_bytes INT NULL COMMENT '创建任务时确定的分片字节数',
    ADD CONSTRAINT ck_upload_task_mode CHECK (upload_mode IN ('SINGLE', 'MULTIPART')),
    ADD CONSTRAINT ck_upload_task_parts CHECK (
        (upload_mode = 'SINGLE' AND multipart_upload_id IS NULL AND part_size_bytes IS NULL)
        OR (upload_mode = 'MULTIPART' AND part_size_bytes IS NOT NULL AND part_size_bytes >= 5242880)
    );
