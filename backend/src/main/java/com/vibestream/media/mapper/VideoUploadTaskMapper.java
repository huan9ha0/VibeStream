package com.vibestream.media.mapper;

import lombok.Data;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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
        private String errorCode;
        private Integer attemptCount;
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
               error_code AS errorCode,
               attempt_count AS attemptCount
        FROM video_upload_task
        WHERE user_id = #{userId}
          AND request_id = #{requestId}
        """)
    Task findByRequest(
            @Param("userId") long userId,
            @Param("requestId") String requestId
    );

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
