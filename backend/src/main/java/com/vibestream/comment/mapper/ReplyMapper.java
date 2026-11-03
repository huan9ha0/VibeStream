package com.vibestream.comment.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface ReplyMapper {
    record Target(long rootId, String nickname) {}
    record Row(long id, String content, LocalDateTime createdAt, long authorId,
               String nickname, String bucket, String objectKey, long likeCount, String replyToNickname, String replyToCommentId) {}

    @Select("""
        SELECT c.id FROM comment c JOIN video v ON v.id=c.video_id AND v.status=0
        WHERE c.id=#{id} AND c.root_comment_id IS NULL AND c.status=0
        """)
    Long visibleRoot(long id);

    @Select("""
        <script>
        SELECT c.id,c.content,c.created_at AS createdAt,u.id AS authorId,u.nickname,
               a.bucket,a.object_key AS objectKey,c.like_count AS likeCount,tu.nickname AS replyToNickname, CAST(t.id AS CHAR) AS replyToCommentId
        FROM comment c JOIN app_user u ON u.id=c.author_id
        LEFT JOIN media_file a ON a.id=u.avatar_file_id AND a.owner_id=u.id AND a.purpose=3 AND a.status=2
        LEFT JOIN comment t ON t.id=c.reply_to_comment_id AND t.video_id=c.video_id AND t.status=0
                            AND (t.id=c.root_comment_id OR t.root_comment_id=c.root_comment_id)
        LEFT JOIN app_user tu ON tu.id=t.author_id
        WHERE c.root_comment_id=#{root} AND c.status=0
        <if test="id != null">
          AND (c.created_at &gt; #{time} OR (c.created_at=#{time} AND c.id &gt; #{id}))
        </if>
        ORDER BY c.created_at,c.id LIMIT 11
        </script>
        """)
    List<Row> page(@Param("root") long root, @Param("time") LocalDateTime time, @Param("id") Long id);

    // 调用方已锁住视频；检查实际目标和一级评论都还可见，且属于同一个视频。
    @Select("""
        SELECT r.id AS rootId,u.nickname FROM comment c
        JOIN comment r ON r.id=COALESCE(c.root_comment_id,c.id) AND r.video_id=c.video_id
               AND r.root_comment_id IS NULL AND r.status=0
        JOIN app_user u ON u.id=c.author_id
        WHERE c.id=#{target} AND c.video_id=#{video} AND c.status=0 FOR UPDATE OF c,r
        """)
    Target lockTarget(@Param("video") long video, @Param("target") long target);
}
