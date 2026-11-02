package com.vibestream.comment.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface CommentListMapper {
    @Select("SELECT comment_count FROM video WHERE id = #{videoId} AND status = 0")
    Long publishedVideoCount(@Param("videoId") long videoId);

    record Row(long id, String content, LocalDateTime createdAt, long authorId,
               String nickname, String bucket, String objectKey, long likeCount, long replyCount) {}

    @Select("""
        <script>
        SELECT c.id, c.content, c.created_at AS createdAt, u.id AS authorId, u.nickname,
               a.bucket, a.object_key AS objectKey, c.like_count AS likeCount,
               (SELECT COUNT(*) FROM comment r WHERE r.root_comment_id = c.id AND r.status = 0) AS replyCount
        FROM comment c
        JOIN app_user u ON u.id = c.author_id
        LEFT JOIN media_file a ON a.id = u.avatar_file_id AND a.owner_id = u.id
                               AND a.purpose = 3 AND a.status = 2
        WHERE c.video_id = #{videoId} AND c.root_comment_id IS NULL AND c.status = 0
        <if test="lastId != null">
          AND (
            <if test="hot">c.like_count &lt; #{likes} OR (c.like_count = #{likes} AND </if>
            (c.created_at &lt; #{time} OR (c.created_at = #{time} AND c.id &lt; #{lastId}))
            <if test="hot">)</if>
          )
        </if>
        ORDER BY <if test="hot">c.like_count DESC,</if> c.created_at DESC, c.id DESC
        LIMIT #{rows}
        </script>
        """)
    List<Row> list(@Param("videoId") long videoId, @Param("hot") boolean hot,
                   @Param("likes") Long likes, @Param("time") LocalDateTime time,
                   @Param("lastId") Long lastId, @Param("rows") int rows);
}
