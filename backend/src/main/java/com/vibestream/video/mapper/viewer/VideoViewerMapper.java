package com.vibestream.video.mapper.viewer;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface VideoViewerMapper {

    @Select("""
            <script>
            SELECT
                v.id AS videoId,
                (vl.user_id IS NOT NULL) AS liked,
                (vf.user_id IS NOT NULL) AS favorited,
                (uf.follower_id IS NOT NULL) AS followingAuthor
            FROM video v
            LEFT JOIN video_like vl
                ON vl.user_id = #{userId}
                AND vl.video_id = v.id
            LEFT JOIN video_favorite vf
                ON vf.user_id = #{userId}
                AND vf.video_id = v.id
            LEFT JOIN user_follow uf
                ON uf.follower_id = #{userId}
                AND uf.followee_id = v.author_id
            WHERE v.status = 0
              AND v.id IN
            <foreach collection="videoIds" item="videoId"
                     open="(" separator="," close=")">
                #{videoId}
            </foreach>
            </script>
            """)
    List<VideoViewerRow> selectViewerStates(
            @Param("userId") Long userId,
            @Param("videoIds") List<Long> videoIds
    );
}