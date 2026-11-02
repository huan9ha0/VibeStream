package com.vibestream.comment.mapper;

import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface CommentLikeMapper {
    record State(String commentId, boolean liked) {}

    @Select("""
        <script>
        SELECT CAST(c.id AS CHAR) AS commentId, (l.comment_id IS NOT NULL) AS liked
        FROM comment c JOIN video v ON v.id=c.video_id AND v.status=0
        LEFT JOIN comment root ON root.id=c.root_comment_id AND root.video_id=c.video_id AND root.status=0
        LEFT JOIN comment_like l ON l.comment_id=c.id AND l.user_id=#{userId}
        WHERE c.status=0 AND (c.root_comment_id IS NULL OR root.id IS NOT NULL)
          AND c.id IN <foreach collection="ids" item="id" open="(" close=")" separator=",">#{id}</foreach>
        </script>
        """)
    List<State> states(@Param("userId") long userId, @Param("ids") List<Long> ids);

    @Select("""
        SELECT id FROM video WHERE status=0 AND id=(SELECT video_id FROM comment WHERE id=#{id}) FOR SHARE
        """)
    Long lockVisibleVideo(long id);

    @Select("""
        SELECT c.id FROM comment c WHERE c.id=#{id} AND c.video_id=#{videoId} AND c.status=0
          AND (c.root_comment_id IS NULL OR EXISTS
              (SELECT 1 FROM comment r WHERE r.id=c.root_comment_id AND r.video_id=c.video_id AND r.status=0))
        FOR UPDATE
        """)
    Long lockVisibleComment(@Param("id") long id, @Param("videoId") long videoId);

    @Select("SELECT COUNT(*) FROM comment_like WHERE user_id=#{userId} AND comment_id=#{id}")
    boolean liked(@Param("userId") long userId, @Param("id") long id);

    @Insert("INSERT INTO comment_like(user_id,comment_id) VALUES(#{userId},#{id})")
    int insert(@Param("userId") long userId, @Param("id") long id);

    @Delete("DELETE FROM comment_like WHERE user_id=#{userId} AND comment_id=#{id}")
    int delete(@Param("userId") long userId, @Param("id") long id);

    @Update("UPDATE comment SET like_count=like_count+#{delta} WHERE id=#{id}")
    int adjust(@Param("id") long id, @Param("delta") int delta);
}
