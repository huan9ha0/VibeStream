package com.vibestream.video.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface CreatorWorksMapper {
    record RankedCard(long id, String caption, long authorId, String nickname, String bucket, String objectKey) {}

    @Select("""
        <script>
        SELECT v.id, v.caption, v.author_id AS authorId, u.nickname, c.bucket, c.object_key AS objectKey
        FROM video v JOIN app_user u ON u.id=v.author_id AND u.status=0
        JOIN media_file f ON f.id=v.video_file_id AND f.owner_id=v.author_id AND f.purpose=1 AND f.status=2
        LEFT JOIN media_file c ON c.id=v.cover_file_id AND c.owner_id=v.author_id AND c.purpose=2 AND c.status=2
        WHERE v.status=0 AND v.id IN
        <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    List<RankedCard> rankedCards(@Param("ids") List<Long> ids);

    record Card(long id,String caption,LocalDateTime publishedAt,String bucket,String objectKey) {}
    record LibraryRow(long id,long authorId,String caption,LocalDateTime publishedAt,
                      String bucket,String objectKey,LocalDateTime relatedAt) {}

    @Select("""
        <script>
        SELECT v.id,v.author_id AS authorId,v.caption,v.published_at AS publishedAt,
               c.bucket,c.object_key AS objectKey,l.created_at AS relatedAt
        FROM <choose><when test="favorites">video_favorite</when><otherwise>video_like</otherwise></choose> l
        JOIN video v ON v.id=l.video_id AND v.status=0
        JOIN app_user a ON a.id=v.author_id AND a.status=0
        JOIN media_file f ON f.id=v.video_file_id AND f.owner_id=v.author_id AND f.purpose=1 AND f.status=2
        LEFT JOIN media_file c ON c.id=v.cover_file_id AND c.owner_id=v.author_id AND c.purpose=2 AND c.status=2
        WHERE l.user_id=#{uid}
        <if test="last != null">
        AND (l.created_at &lt; #{time} OR (l.created_at=#{time} AND l.video_id &lt; #{last}))
        </if>
        ORDER BY l.created_at DESC,l.video_id DESC LIMIT 13
        </script>
        """)
    List<LibraryRow> libraryCards(@Param("uid") long uid,@Param("time") LocalDateTime time,
                               @Param("last") Long last,@Param("favorites") boolean favorites);

    record Play(long authorId,String nickname,String caption,long commentCount,long likeCount,LocalDateTime publishedAt,String bucket,String objectKey,String avatarBucket,String avatarKey,String economyBucket,String economyKey) {}

    @Select("SELECT COUNT(*) FROM app_user WHERE id=#{id} AND status=0")
    boolean visibleUser(long id);

    @Select("""
        <script>
        SELECT v.id,v.caption,v.published_at AS publishedAt,c.bucket,c.object_key AS objectKey
        FROM video v JOIN media_file f ON f.id=v.video_file_id AND f.owner_id=v.author_id AND f.purpose=1 AND f.status=2
        LEFT JOIN media_file c ON c.id=v.cover_file_id AND c.owner_id=v.author_id AND c.purpose=2 AND c.status=2
        WHERE v.author_id=#{uid} AND v.status=0
        <if test="last != null">
        AND (v.published_at &lt; #{time} OR (v.published_at=#{time} AND v.id &lt; #{last}))
        </if>
        ORDER BY v.published_at DESC,v.id DESC LIMIT 13
        </script>
        """)
    List<Card> cards(@Param("uid")long uid,@Param("time")LocalDateTime time,@Param("last")Long last);

    @Select("""
        SELECT u.id AS authorId,u.nickname,v.caption,v.comment_count AS commentCount,v.like_count AS likeCount,
               v.published_at AS publishedAt,f.bucket,f.object_key AS objectKey,
               a.bucket AS avatarBucket,a.object_key AS avatarKey,e.bucket AS economyBucket,e.object_key AS economyKey
        FROM video v JOIN app_user u ON u.id=v.author_id AND u.status=0
        JOIN media_file f ON f.id=v.video_file_id AND f.owner_id=v.author_id AND f.purpose=1 AND f.status=2
        LEFT JOIN media_file a ON a.id=u.avatar_file_id AND a.owner_id=u.id AND a.purpose=3 AND a.status=2
        LEFT JOIN video_economy_task t ON t.video_id=v.id AND t.status='READY'
        LEFT JOIN media_file e ON e.id=t.file_id AND e.owner_id=v.author_id AND e.status=2 AND e.purpose=1
        WHERE v.id=#{id} AND v.status=0
        """)
    Play playable(long id);
}
