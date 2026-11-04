package com.vibestream.user.mapper;

import org.apache.ibatis.annotations.*;

@Mapper
public interface ProfileEditMapper {
    record Account(String nickname, String bio, Long avatarFileId, int status) {}
    record Image(String bucket, String objectKey) {}

    @Select("SELECT nickname, bio, avatar_file_id AS avatarFileId, status FROM app_user WHERE id=#{id} FOR UPDATE")
    Account lockAccount(long id);

    @Update("UPDATE app_user SET nickname=#{nickname}, bio=#{bio}, avatar_file_id=#{avatar} WHERE id=#{id}")
    int save(@Param("id") long id, @Param("nickname") String nickname, @Param("bio") String bio,
             @Param("avatar") Long avatar);

    @Update("""
        UPDATE media_file SET status=2, expires_at=NULL
        WHERE id=#{id} AND owner_id=#{owner} AND purpose=3 AND status=1 AND expires_at>UTC_TIMESTAMP(3)
        """)
    int attach(@Param("id") long id, @Param("owner") long owner);

    @Update("""
        UPDATE media_file SET status=3, next_cleanup_at=UTC_TIMESTAMP(3)
        WHERE id=#{id} AND owner_id=#{owner} AND purpose=3 AND status=2
        """)
    int retire(@Param("id") long id, @Param("owner") long owner);

    @Select("""
        SELECT bucket, object_key AS objectKey FROM media_file
        WHERE id=#{id} AND owner_id=#{owner} AND purpose=3 AND status=2
        """)
    Image image(@Param("id") long id, @Param("owner") long owner);
}
