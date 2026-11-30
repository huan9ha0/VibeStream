package com.vibestream.user.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PublicProfileMapper {
    record Row(String nickname,String bio,String bucket,String objectKey,long workCount,long followingCount,long followerCount) {}

    @Select("""
        SELECT u.nickname,u.bio,a.bucket,a.object_key AS objectKey,
            (SELECT COUNT(*) FROM video v JOIN media_file f ON f.id=v.video_file_id
             AND f.owner_id=v.author_id AND f.purpose=1 AND f.status=2
             WHERE v.author_id=u.id AND v.status=0) AS workCount,
            (SELECT COUNT(*) FROM user_follow r JOIN app_user t ON t.id=r.followee_id AND t.status=0
             WHERE r.follower_id=u.id) AS followingCount,
            (SELECT COUNT(*) FROM user_follow r JOIN app_user t ON t.id=r.follower_id AND t.status=0
             WHERE r.followee_id=u.id) AS followerCount
        FROM app_user u LEFT JOIN media_file a ON a.id=u.avatar_file_id AND a.owner_id=u.id
             AND a.purpose=3 AND a.status=2
        WHERE u.id=#{id} AND u.status=0
        """)
    Row profile(long id);
}
