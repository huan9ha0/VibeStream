package com.vibestream.media.mapper;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface UploadMapper {
    @Getter @RequiredArgsConstructor
    class Upload {
        @Setter private Long id;
        private final long owner;
        private final String bucket;
        private final String key;
        private final String name;
    }
    record FileRow(long id,int status,boolean fresh) {}
    record Garbage(long id,String bucket,String objectKey) {}

    @Insert("""
        INSERT INTO media_file(owner_id,purpose,bucket,object_key,original_name,status,expires_at)
        VALUES(#{owner},1,#{bucket},#{key},#{name},0,UTC_TIMESTAMP(3)+INTERVAL 24 HOUR)
        """)
    @Options(useGeneratedKeys=true,keyProperty="id")
    int reserve(Upload upload);

    @Insert("""
        INSERT INTO media_file(owner_id,purpose,bucket,object_key,original_name,status,expires_at)
        VALUES(#{owner},2,#{bucket},#{key},#{name},0,UTC_TIMESTAMP(3)+INTERVAL 24 HOUR)
        """)
    @Options(useGeneratedKeys=true,keyProperty="id")
    int reserveCover(Upload upload);

    @Insert("""
        INSERT INTO media_file(owner_id,purpose,bucket,object_key,original_name,status,expires_at)
        VALUES(#{owner},3,#{bucket},#{key},#{name},0,UTC_TIMESTAMP(3)+INTERVAL 24 HOUR)
        """)
    @Options(useGeneratedKeys=true,keyProperty="id")
    int reserveAvatar(Upload upload);

    @Update("""
        UPDATE media_file SET status=1,content_type='video/mp4',size_bytes=#{size},duration_ms=#{ms},
               width=#{width},height=#{height},expires_at=UTC_TIMESTAMP(3)+INTERVAL 24 HOUR
        WHERE id=#{id} AND status=0 AND expires_at>UTC_TIMESTAMP(3)
        """)
    int ready(@Param("id")long id,@Param("size")long size,@Param("ms")long ms,
              @Param("width")int width,@Param("height")int height);

    @Update("""
        UPDATE media_file SET status=1,content_type=#{contentType},size_bytes=#{size},
               width=#{width},height=#{height},expires_at=UTC_TIMESTAMP(3)+INTERVAL 24 HOUR
        WHERE id=#{id} AND status=0 AND expires_at>UTC_TIMESTAMP(3)
        """)
    int readyAvatar(@Param("id")long id,@Param("contentType")String contentType,
                    @Param("size")long size,@Param("width")int width,@Param("height")int height);

    @Select("""
        SELECT id,status,(expires_at>UTC_TIMESTAMP(3)) IS TRUE AS fresh FROM media_file
        WHERE id=#{id} AND owner_id=#{owner} AND purpose=1 FOR UPDATE
        """)
    FileRow lockForPublish(@Param("id")long id,@Param("owner")long owner);
    @Update("UPDATE media_file SET status=2,expires_at=NULL WHERE id=#{id} AND status=1 AND expires_at>UTC_TIMESTAMP(3)")
    int associate(long id);

    @Update("""
        UPDATE media_file SET status=3,next_cleanup_at=UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE
        WHERE id=#{id} AND status=0
        """)
    int abandon(long id);
    @Update("""
        UPDATE media_file SET status=3,next_cleanup_at=UTC_TIMESTAMP(3)
        WHERE purpose IN (1,2,3) AND ((purpose=1 AND object_key LIKE 'uploads/videos/%') OR (purpose=2 AND object_key LIKE 'uploads/covers/%') OR (purpose=3 AND object_key LIKE 'uploads/avatars/%')) AND status IN (0,1)
        AND expires_at<=UTC_TIMESTAMP(3) ORDER BY expires_at,id LIMIT 25
        """)
    int expire();
    @Select("""
        SELECT id,bucket,object_key AS objectKey FROM media_file WHERE status=3 AND purpose IN (1,2,3)
        AND next_cleanup_at<=UTC_TIMESTAMP(3) AND ((purpose=1 AND object_key LIKE 'uploads/videos/%') OR (purpose=2 AND object_key LIKE 'uploads/covers/%') OR (purpose=3 AND object_key LIKE 'uploads/avatars/%'))
        ORDER BY next_cleanup_at,id LIMIT 25
        """)
    List<Garbage> due();
    @Update("UPDATE media_file SET status=4,next_cleanup_at=NULL WHERE id=#{id} AND status=3")
    int cleaned(long id);
    @Update("""
        UPDATE media_file SET cleanup_attempts=cleanup_attempts+1,next_cleanup_at=UTC_TIMESTAMP(3)+INTERVAL 10 MINUTE
        WHERE id=#{id} AND status=3
        """)
    int defer(long id);
}
