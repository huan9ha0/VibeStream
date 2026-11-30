CREATE TABLE IF NOT EXISTS video_economy_task (
    video_id BIGINT NOT NULL PRIMARY KEY,
    status VARCHAR(12) NOT NULL DEFAULT 'QUEUED',
    attempts INT NOT NULL DEFAULT 0,
    available_at DATETIME(3) NULL DEFAULT CURRENT_TIMESTAMP(3),
    file_id BIGINT NULL,
    KEY idx_economy_due (available_at, video_id),
    CHECK (status IN ('QUEUED','RUNNING','READY','SKIPPED','FAILED')),
    CHECK ((status = 'READY') = (file_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
