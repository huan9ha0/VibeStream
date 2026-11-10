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
        private LocalDateTime expiresAt;
        private Long videoFileId;
        private String caption;
        private Long videoId;
        private String errorCode;
        private Integer attemptCount;
        private Long stateVersion;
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

    @Insert("""
        INSERT INTO video_upload_task (
            user_id, request_id, file_name, expected_size,
            bucket, object_key, status, expires_at
        )
        VALUES (
            #{userId}, #{requestId}, #{fileName}, #{expectedSize},
            #{bucket}, #{objectKey}, 'UPLOADING',
            UTC_TIMESTAMP(3) + INTERVAL 24 HOUR
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Task task);
}
