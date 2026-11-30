package com.vibestream.comment.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface CommentDeleteMapper {
    @Select("""
        SELECT id FROM video WHERE id=(SELECT video_id FROM comment WHERE id=#{id} AND author_id=#{actor})
        FOR UPDATE
        """)
    Long lockOwnedVideo(@Param("id") long id, @Param("actor") long actor);

    @Select("""
        SELECT id FROM comment WHERE id=(SELECT COALESCE(root_comment_id,id) FROM comment
            WHERE id=#{id} AND author_id=#{actor} AND video_id=#{video}) AND video_id=#{video}
        AND root_comment_id IS NULL FOR UPDATE
        """)
    Long lockRoot(@Param("id") long id, @Param("actor") long actor, @Param("video") long video);

    @Update("""
        UPDATE comment SET status=1, content='', deleted_at=CURRENT_TIMESTAMP(3)
        WHERE id=#{id} AND video_id=#{video} AND author_id=#{actor} AND status=0
        """)
    int removeOwned(@Param("id") long id, @Param("actor") long actor, @Param("video") long video);

    @Update("""
        UPDATE comment SET status=1, content='', deleted_at=CURRENT_TIMESTAMP(3)
        WHERE root_comment_id=#{root} AND video_id=#{video} AND status=0
        """)
    int removeReplies(@Param("root") long root, @Param("video") long video);

    @Update("""
        UPDATE video SET comment_count=comment_count-#{removed}
        WHERE id=#{video} AND comment_count>=#{removed}
        """)
    int decrement(@Param("video") long video, @Param("removed") long removed);
}
