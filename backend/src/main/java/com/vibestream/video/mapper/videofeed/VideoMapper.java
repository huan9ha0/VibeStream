package com.vibestream.video.mapper.videofeed;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.vibestream.video.entity.Video;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface VideoMapper extends BaseMapper<Video> {

    @Select("""
        <script>
        SELECT
            v.id AS id,
            v.caption AS caption,
            v.published_at AS publishedAt,
            v.like_count AS likeCount,
            v.favorite_count AS favoriteCount,
            v.comment_count AS commentCount,
            u.id AS authorId,
            u.nickname AS authorNickname,
            vf.duration_ms AS durationMs,
            vf.bucket AS videoBucket,
            vf.object_key AS videoObjectKey,
            cf.bucket AS coverBucket,
            cf.object_key AS coverObjectKey,
            af.bucket AS avatarBucket,
            af.object_key AS avatarObjectKey
        FROM video v
        JOIN app_user u
            ON u.id = v.author_id
        JOIN media_file vf
            ON vf.id = v.video_file_id
            AND vf.owner_id = v.author_id
            AND vf.purpose = 1
            AND vf.status = 2
        LEFT JOIN media_file cf
            ON cf.id = v.cover_file_id
            AND cf.owner_id = v.author_id
            AND cf.purpose = 2
            AND cf.status = 2
        LEFT JOIN media_file af
            ON af.id = u.avatar_file_id
            AND af.owner_id = u.id
            AND af.purpose = 3
            AND af.status = 2
        WHERE v.status = 0
        <if test="lastPublishedAt != null and lastId != null">
            AND (
                v.published_at &lt; #{lastPublishedAt}
                OR (
                    v.published_at = #{lastPublishedAt}
                    AND v.id &lt; #{lastId}
                )
            )
        </if>
        ORDER BY v.published_at DESC, v.id DESC
        LIMIT 6
        </script>
        """)
    List<VideoFeedRow> selectFeed(
            @Param("lastPublishedAt") LocalDateTime lastPublishedAt,
            @Param("lastId") Long lastId
    );

    @Select("""
        <script>
        SELECT id
        FROM video
        WHERE status = 0
          AND id IN
        <foreach collection="videoIds" item="videoId"
                 open="(" separator="," close=")">
            #{videoId}
        </foreach>
        </script>
        """)
    List<Long> selectPublishedIds(
            @Param("videoIds") List<Long> videoIds
    );

    
}
