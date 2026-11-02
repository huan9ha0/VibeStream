package com.vibestream.comment.mapper;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface CommentWriteMapper {
    record Author(long id, String nickname, String bucket, String objectKey) {}

    @Select("""
        SELECT u.id, u.nickname, a.bucket, a.object_key AS objectKey
        FROM app_user u
        LEFT JOIN media_file a ON a.id = u.avatar_file_id AND a.owner_id = u.id
                               AND a.purpose = 3 AND a.status = 2
        WHERE u.id = #{userId} AND u.status = 0
        """)
    Author findActiveAuthor(@Param("userId") long userId);

    @Select("SELECT id FROM video WHERE id = #{videoId} AND status = 0 FOR UPDATE")
    Long lockPublishedVideo(@Param("videoId") long videoId);

    @Getter
    @RequiredArgsConstructor
    class NewComment {
        @Setter private Long id;
        private final long videoId;
        private final long authorId;
        private final String content;
        private final LocalDateTime createdAt;
        private final Long rootId;
        private final Long targetId;
    }

    @Insert("""
        INSERT INTO comment (video_id, author_id, content, created_at, root_comment_id, reply_to_comment_id)
        VALUES (#{videoId}, #{authorId}, #{content}, #{createdAt}, #{rootId}, #{targetId})
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertComment(NewComment comment);

    @Update("UPDATE video SET comment_count = comment_count + 1 WHERE id = #{videoId} AND status = 0")
    int incrementCount(@Param("videoId") long videoId);
}
