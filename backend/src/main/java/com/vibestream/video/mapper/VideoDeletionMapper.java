package com.vibestream.video.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface VideoDeletionMapper {

    record Target(long authorId, int status) {}

    @Select("SELECT status FROM app_user WHERE id = #{userId} FOR SHARE")
    Integer lockUserStatus(@Param("userId") long userId);

    @Select("SELECT author_id AS authorId, status FROM video WHERE id = #{videoId} FOR UPDATE")
    Target lockVideo(@Param("videoId") long videoId);

    @Update("UPDATE video SET status = 1, deleted_at = UTC_TIMESTAMP(3) WHERE id = #{videoId} AND author_id = #{userId} AND status = 0")
    int markDeleted(@Param("videoId") long videoId, @Param("userId") long userId);
}
