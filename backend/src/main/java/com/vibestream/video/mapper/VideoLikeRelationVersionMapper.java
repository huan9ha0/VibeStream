package com.vibestream.video.mapper;

import com.vibestream.video.mq.VideoLikeCommand;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 点赞关系的版本状态：每对 (user, video) 一行，记录已应用的最高版本及其目标状态。
 *
 * <p>这张表替代了原先的 video_like_operation 日志：日志按操作累积，MAX(version)
 * 需要遍历每个关系的历史；状态表只有一行，查询与历史无关。
 */
@Mapper
public interface VideoLikeRelationVersionMapper {

    record Row(Long userId, Long videoId, Long version, Boolean liked) {
    }

    @Select("""
        <script>
        SELECT user_id AS userId, video_id AS videoId, version, liked
        FROM video_like_relation_version
        WHERE (user_id, video_id) IN
        <foreach collection="commands" item="command"
                 open="(" separator="," close=")">
            (#{command.userId}, #{command.videoId})
        </foreach>
        </script>
        """)
    List<Row> selectVersions(@Param("commands") List<VideoLikeCommand> commands);

    /**
     * 只允许版本前进：并发或重投时较小的版本不会覆盖较大的版本。
     * 同一事务内同一关系可能出现多次，取最终值，因此用 GREATEST 收敛。
     */
    @Insert("""
        <script>
        INSERT INTO video_like_relation_version (user_id, video_id, version, liked)
        VALUES
        <foreach collection="rows" item="row" separator=",">
            (#{row.userId}, #{row.videoId}, #{row.version}, #{row.liked})
        </foreach>
        AS incoming
        ON DUPLICATE KEY UPDATE
            liked = IF(incoming.version > video_like_relation_version.version,
                       incoming.liked, video_like_relation_version.liked),
            version = GREATEST(video_like_relation_version.version, incoming.version)
        </script>
        """)
    int upsertVersions(@Param("rows") List<Row> rows);
}
