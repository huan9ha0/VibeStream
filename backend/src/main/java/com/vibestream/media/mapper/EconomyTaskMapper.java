package com.vibestream.media.mapper;

import org.apache.ibatis.annotations.*;

@Mapper
public interface EconomyTaskMapper {
    record Task(long videoId, int attempts) {}
    record Source(long owner, String bucket, String objectKey, long sizeBytes, long durationMs,
                  int width, int height) {}

    @Select("""
        SELECT video_id AS videoId, attempts FROM video_economy_task
        WHERE available_at <= UTC_TIMESTAMP(3) ORDER BY available_at, video_id
        LIMIT 1 FOR UPDATE SKIP LOCKED
        """)
    Task next();

    @Update("""
        UPDATE video_economy_task SET status='RUNNING', attempts=attempts+1,
          available_at=UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE WHERE video_id=#{videoId}
        """)
    int claim(long videoId);

    @Select("""
        SELECT v.author_id AS owner, f.bucket, f.object_key AS objectKey, f.size_bytes AS sizeBytes, f.duration_ms AS durationMs, f.width, f.height
        FROM video v JOIN media_file f ON f.id=v.video_file_id AND f.status=2
        WHERE v.id=#{videoId} AND v.status=0
        """)
    Source source(long videoId);

    @Select("SELECT status FROM video WHERE id=#{videoId} FOR SHARE")
    Integer lockVideo(long videoId);

    @Update("""
        UPDATE video_economy_task SET status=#{status},file_id=#{fileId},
          available_at=IF(#{status}='QUEUED',UTC_TIMESTAMP(3)+INTERVAL 30 SECOND,NULL)
        WHERE video_id=#{videoId} AND attempts=#{attempt} AND status='RUNNING'
        """)
    int finish(@Param("videoId") long videoId, @Param("attempt") int attempt,
               @Param("status") String status, @Param("fileId") Long fileId);
}
