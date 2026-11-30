package com.vibestream.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.vibestream.user.entity.AppUser;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AppUserMapper extends BaseMapper<AppUser> {

    @Select("""
            SELECT id, username, nickname, bio, avatar_file_id AS avatarFileId, status
            FROM app_user
            WHERE id = #{id}
            """)
    AppUser findProfileById(@Param("id") Long id);

    @Select("""
            SELECT id, username, password_hash AS passwordHash,
                   nickname, status
            FROM app_user
            WHERE username = #{username}
            """)
    AppUser findByUsername(@Param("username") String username);
}