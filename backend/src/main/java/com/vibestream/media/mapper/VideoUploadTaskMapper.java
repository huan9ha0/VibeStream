package com.vibestream.media.mapper;

import lombok.Data;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface VideoUploadTaskMapper {

    @Data
    class Task {
        private Long id;
        private Long userId;
        private String requestId;
        private String fileName;
        private Long expectedSize;
        private String bucket;
        private String objectKey;
        private String status;
        private String uploadMode = "SINGLE";
        private String multipartUploadId;
        private String sourceEtag;
        private Integer partSizeBytes;
        private LocalDateTime expiresAt;
        private Long videoFileId;
        private String caption;
        private Long videoId;
        private String errorCode;
        private Integer attemptCount;
        private Long stateVersion;
        private String traceId;
        private Boolean fresh;
    }

    @Select("""
        SELECT id,
               user_id AS userId,
               request_id AS requestId,
               file_name AS fileName,
               expected_size AS expectedSize,
               bucket,
               object_key AS objectKey,
               status,
               upload_mode AS uploadMode,
               multipart_upload_id AS multipartUploadId,
               source_etag AS sourceEtag,
               part_size_bytes AS partSizeBytes,
               expires_at AS expiresAt,
               video_file_id AS videoFileId,
               caption,
               video_id AS videoId,
               error_code AS errorCode,
               attempt_count AS attemptCount,
               state_version AS stateVersion,
               (expires_at IS NULL OR expires_at > UTC_TIMESTAMP(3)) AS fresh
        FROM video_upload_task
        WHERE user_id = #{userId}
          AND request_id = #{requestId}
        """)
    Task findByRequest(
            @Param("userId") long userId,
            @Param("requestId") String requestId
    );

    @Select("""
        SELECT id,
               user_id AS userId,
               request_id AS requestId,
               file_name AS fileName,
               expected_size AS expectedSize,
               bucket,
               object_key AS objectKey,
               status,
               upload_mode AS uploadMode,
               multipart_upload_id AS multipartUploadId,
               source_etag AS sourceEtag,
               part_size_bytes AS partSizeBytes,
               expires_at AS expiresAt,
               video_file_id AS videoFileId,
               caption,
               video_id AS videoId,
               error_code AS errorCode,
               attempt_count AS attemptCount,
               state_version AS stateVersion,
               (expires_at IS NULL OR expires_at > UTC_TIMESTAMP(3)) AS fresh
        FROM video_upload_task
        WHERE user_id = #{userId}
          AND id = #{taskId}
        """)
    Task findOwned(@Param("userId") long userId, @Param("taskId") long taskId);

    @Update("""
        UPDATE video_upload_task
        SET status = 'QUEUED', source_etag = #{etag}, caption = #{caption},
            state_version = state_version + 1,
            next_attempt_at = UTC_TIMESTAMP(3), error_code = NULL
        WHERE id = #{taskId} AND user_id = #{userId}
          AND status = 'UPLOADING' AND state_version = #{version} AND caption IS NULL
          AND expires_at > UTC_TIMESTAMP(3)
        """)
    int queue(@Param("userId") long userId, @Param("taskId") long taskId,
              @Param("version") long version, @Param("etag") String etag,
              @Param("caption") String caption);

    @Update("""
        UPDATE video_upload_task
        SET lease_until = UTC_TIMESTAMP(3) + INTERVAL 30 SECOND,
            state_version = state_version + 1
        WHERE id = #{id} AND state_version = #{version}
          AND upload_mode = 'MULTIPART' AND multipart_upload_id IS NULL
          AND status = 'UPLOADING' AND caption IS NULL AND expires_at > UTC_TIMESTAMP(3)
          AND (lease_until IS NULL OR lease_until <= UTC_TIMESTAMP(3))
        """)
    int claimMultipartInitialization(@Param("id") long id, @Param("version") long version);

    @Update("""
        UPDATE video_upload_task
        SET multipart_upload_id = #{uploadId}, lease_until = NULL,
            state_version = state_version + 1
        WHERE id = #{id} AND state_version = #{version}
          AND upload_mode = 'MULTIPART' AND multipart_upload_id IS NULL
          AND status = 'UPLOADING' AND caption IS NULL AND expires_at > UTC_TIMESTAMP(3)
          AND lease_until > UTC_TIMESTAMP(3)
        """)
    int saveMultipartUpload(@Param("id") long id, @Param("version") long version,
                            @Param("uploadId") String uploadId);

    @Update("""
        UPDATE video_upload_task SET lease_until = NULL
        WHERE id = #{id} AND state_version = #{version}
          AND status = 'UPLOADING' AND multipart_upload_id IS NULL
        """)
    void releaseMultipartInitialization(@Param("id") long id, @Param("version") long version);

    @Update("""
        UPDATE video_upload_task SET source_etag=#{etag},state_version=state_version+1
        WHERE id=#{id} AND user_id=#{owner} AND status='UPLOADING' AND caption IS NULL
          AND upload_mode='MULTIPART' AND source_etag IS NULL AND expires_at>UTC_TIMESTAMP(3)
        """)
    int markMultipartComplete(@Param("owner") long owner, @Param("id") long id, @Param("etag") String etag);

    record SourceCleanupDecision(Boolean eligible, boolean referenced) {}

    @Select("""
        SELECT
          (SELECT CASE
            WHEN status IN ('PUBLISHED','CANCELLED','EXPIRED') THEN 1
            WHEN status IN ('UPLOADING','READY','FAILED') AND expires_at<=UTC_TIMESTAMP(3) THEN 1
            ELSE 0 END AND (lease_until IS NULL OR lease_until<=UTC_TIMESTAMP(3))
           FROM video_upload_task WHERE bucket=#{bucket} AND object_key=#{key}) AS eligible,
          EXISTS(SELECT 1 FROM media_file WHERE bucket=#{bucket} AND object_key=#{key}
                 AND status IN (0,1,2)) AS referenced
        """)
    SourceCleanupDecision sourceCleanupDecision(@Param("bucket") String bucket, @Param("key") String key);

    @Update("""
        UPDATE video_upload_task SET status='EXPIRED',state_version=state_version+1,lease_until=NULL
        WHERE status='UPLOADING' AND caption IS NULL AND expires_at<=UTC_TIMESTAMP(3)
          AND (lease_until IS NULL OR lease_until<=UTC_TIMESTAMP(3))
        ORDER BY expires_at,id LIMIT 100
        """)
    int expireUnsubmitted();

    @Insert("""
        INSERT INTO video_upload_task (
            user_id, request_id, file_name, expected_size,
            bucket, object_key, status, expires_at, upload_mode, part_size_bytes, trace_id
        )
        VALUES (
            #{userId}, #{requestId}, #{fileName}, #{expectedSize},
            #{bucket}, #{objectKey}, 'UPLOADING',
            UTC_TIMESTAMP(3) + INTERVAL 24 HOUR, #{uploadMode}, #{partSizeBytes}, #{traceId}
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Task task);

    /** 各状态任务数，用于业务指标采样。 */
    @Select("SELECT status AS status, COUNT(*) AS total FROM video_upload_task GROUP BY status")
    java.util.List<java.util.Map<String, Object>> countByStatusRaw();

    default java.util.Map<String, Long> countByStatus() {
        var result = new java.util.LinkedHashMap<String, Long>();
        for (var row : countByStatusRaw()) {
            result.put(String.valueOf(row.get("status")), ((Number) row.get("total")).longValue());
        }
        return result;
    }
}
