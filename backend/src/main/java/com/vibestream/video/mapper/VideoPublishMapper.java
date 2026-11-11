package com.vibestream.video.mapper;

import org.apache.ibatis.annotations.*;
@Mapper
public interface VideoPublishMapper {
    record Existing(String caption,int status) {}
    @Select("SELECT caption,status FROM video WHERE video_file_id=#{file} AND author_id=#{owner}")
    Existing existing(@Param("file")long file,@Param("owner")long owner);
    @Insert("INSERT INTO video(author_id,video_file_id,caption) VALUES(#{owner},#{file},#{caption})")
    int publish(@Param("file")long file,@Param("owner")long owner,@Param("caption")String caption);

    @Insert("INSERT INTO video(author_id,video_file_id,cover_file_id,caption) VALUES(#{owner},#{file},#{cover},#{caption})")
    int publishWithCover(@Param("owner") long owner, @Param("file") long file,
                         @Param("cover") long cover, @Param("caption") String caption);

    @Select("SELECT id FROM video WHERE video_file_id=#{file}")
    long idByFile(long file);
}
