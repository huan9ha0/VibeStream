package com.vibestream.social.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface FollowMapper {

    @Select("SELECT status FROM app_user WHERE id = #{userId} FOR SHARE")
    Integer lockUserStatus(@Param("userId") Long userId);

    @Select("""
            SELECT EXISTS(SELECT 1 FROM user_follow f
                WHERE f.follower_id=#{followerId} AND f.followee_id=u.id)
            FROM app_user u WHERE u.id=#{followeeId}
            """)
    Boolean followingTarget(@Param("followerId") Long followerId, @Param("followeeId") Long followeeId);

    @Insert("""
            INSERT INTO user_follow (follower_id, followee_id) VALUES (#{followerId}, #{followeeId})
            ON DUPLICATE KEY UPDATE created_at=user_follow.created_at
            """)
    int insert(@Param("followerId") Long followerId, @Param("followeeId") Long followeeId);

    @Delete("DELETE FROM user_follow WHERE follower_id = #{followerId} AND followee_id = #{followeeId}")
    int delete(@Param("followerId") Long followerId, @Param("followeeId") Long followeeId);
}
