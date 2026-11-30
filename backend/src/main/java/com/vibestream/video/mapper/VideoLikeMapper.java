package com.vibestream.video.mapper;

import com.vibestream.video.mq.VideoLikeCommand;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface VideoLikeMapper {

    @Insert("""
            INSERT INTO video_like (user_id, video_id)
            VALUES (#{userId}, #{videoId})
            """)
    int insertLike(
            @Param("userId") Long userId,
            @Param("videoId") Long videoId
    );

    @Delete("""
            DELETE FROM video_like
            WHERE user_id = #{userId}
              AND video_id = #{videoId}
            """)
    int deleteLike(
            @Param("userId") Long userId,
            @Param("videoId") Long videoId
    );

    @Select("""
        <script>
        SELECT
            user_id AS userId,
            video_id AS videoId
        FROM video_like
        WHERE (user_id, video_id) IN
        <foreach collection="commands" item="command"
                 open="(" separator="," close=")">
            (#{command.userId}, #{command.videoId})
        </foreach>
        FOR UPDATE
        </script>
        """)
    List<VideoLikeState> selectLikesForUpdate(
            @Param("commands") List<VideoLikeCommand> commands
    );

    @Insert("""
        <script>
        INSERT INTO video_like (
            user_id,
            video_id,
            created_at
        )
        VALUES
        <foreach collection="likes" item="like" separator=",">
            (
                #{like.userId},
                #{like.videoId},
                CURRENT_TIMESTAMP(3)
            )
        </foreach>
        AS incoming
        ON DUPLICATE KEY UPDATE
            created_at = incoming.created_at
        </script>
        """)
    int upsertLikes(
            @Param("likes") List<VideoLikeState> likes
    );

    @Delete("""
        <script>
        DELETE FROM video_like
        WHERE (user_id, video_id) IN
        <foreach collection="likes" item="like"
                 open="(" separator="," close=")">
            (#{like.userId}, #{like.videoId})
        </foreach>
        </script>
        """)
    int deleteLikes(
            @Param("likes") List<VideoLikeState> likes
    );

    @Select("""
        SELECT status
        FROM video
        WHERE id = #{videoId}
        """)
    Integer selectStatus(
            @Param("videoId") Long videoId
    );

    /**
     * 增量累加展示计数。用 `like_count + delta` 而不是重算绝对值：
     * 这样多个汇总线程即使只拿到部分桶也能安全推进，不会写成错误总数。
     */
    @Update("""
        UPDATE video
        SET like_count = like_count + #{delta}
        WHERE id = #{videoId}
          AND status = 0
        """)
    int addLikeCount(
            @Param("videoId") Long videoId,
            @Param("delta") long delta
    );
}
