package com.vibestream.social.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface FollowMapper {

    record ListRow(Long id, String nickname, String bucket, String objectKey,
                   LocalDateTime relatedAt, Boolean following) {}

    @Select("""
            <script>
            SELECT u.id, u.nickname, a.bucket, a.object_key AS objectKey,
                   r.created_at AS relatedAt, CAST(NULL AS UNSIGNED) AS following
            FROM user_follow r
            JOIN app_user u ON u.id = r.followee_id AND u.status = 0
            LEFT JOIN media_file a ON a.id = u.avatar_file_id AND a.owner_id = u.id
                 AND a.purpose = 3 AND a.status = 2
            WHERE r.follower_id = #{userId}
            <if test="lastRelatedAt != null">
              AND (r.created_at &lt; #{lastRelatedAt}
                   OR (r.created_at = #{lastRelatedAt} AND r.followee_id &lt; #{lastId}))
            </if>
            ORDER BY r.created_at DESC, r.followee_id DESC
            LIMIT #{rows}
            </script>
            """)
    List<ListRow> listFollowing(@Param("userId") Long userId,
                                @Param("lastRelatedAt") LocalDateTime lastRelatedAt,
                                @Param("lastId") Long lastId,
                                @Param("rows") int rows);

    @Select("""
            <script>
            SELECT u.id, u.nickname, a.bucket, a.object_key AS objectKey,
                   r.created_at AS relatedAt,
                   EXISTS(SELECT 1 FROM user_follow back
                          WHERE back.follower_id = #{userId} AND back.followee_id = u.id) AS following
            FROM user_follow r
            JOIN app_user u ON u.id = r.follower_id AND u.status = 0
            LEFT JOIN media_file a ON a.id = u.avatar_file_id AND a.owner_id = u.id
                 AND a.purpose = 3 AND a.status = 2
            WHERE r.followee_id = #{userId}
            <if test="lastRelatedAt != null">
              AND (r.created_at &lt; #{lastRelatedAt}
                   OR (r.created_at = #{lastRelatedAt} AND r.follower_id &lt; #{lastId}))
            </if>
            ORDER BY r.created_at DESC, r.follower_id DESC
            LIMIT #{rows}
            </script>
            """)
    List<ListRow> listFollowers(@Param("userId") Long userId,
                                @Param("lastRelatedAt") LocalDateTime lastRelatedAt,
                                @Param("lastId") Long lastId,
                                @Param("rows") int rows);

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
