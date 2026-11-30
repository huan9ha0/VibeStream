package com.vibestream.video.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface FavoriteMapper {

    @Select("SELECT status FROM app_user WHERE id = #{userId} FOR SHARE")
    Integer lockUserStatus(@Param("userId") Long userId);

    @Select("SELECT status FROM video WHERE id = #{videoId} FOR UPDATE")
    Integer lockVideoStatus(@Param("videoId") Long videoId);

    @Select("""
            SELECT v.id
            FROM video v
            JOIN app_user author ON author.id = v.author_id AND author.status = 0
            JOIN media_file vf ON vf.id = v.video_file_id
                AND vf.owner_id = v.author_id AND vf.purpose = 1 AND vf.status = 2
            WHERE v.id = #{videoId} AND v.status = 0
            FOR SHARE
            """)
    Long selectVisibleVideoForShare(@Param("videoId") Long videoId);

    @Select("""
            SELECT EXISTS(
                SELECT 1 FROM video_favorite
                WHERE user_id = #{userId} AND video_id = #{videoId}
            )
            """)
    boolean exists(@Param("userId") Long userId, @Param("videoId") Long videoId);

    @Insert("""
            INSERT INTO video_favorite (user_id, video_id, created_at)
            VALUES (#{userId}, #{videoId}, CURRENT_TIMESTAMP(3))
            """)
    int insert(@Param("userId") Long userId, @Param("videoId") Long videoId);

    @Delete("""
            DELETE FROM video_favorite
            WHERE user_id = #{userId} AND video_id = #{videoId}
            """)
    int delete(@Param("userId") Long userId, @Param("videoId") Long videoId);

    @Update("""
            UPDATE video
            SET favorite_count = favorite_count + #{delta}
            WHERE id = #{videoId} AND status = 0
              AND favorite_count + #{delta} >= 0
            """)
    int changeFavoriteCount(@Param("videoId") Long videoId, @Param("delta") int delta);
}
