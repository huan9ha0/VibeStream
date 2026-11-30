package com.vibestream.video.playstats;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface PlayStatsMapper {
    @Select("SELECT EXISTS(SELECT 1 FROM video WHERE id=#{videoId} AND status=0)")
    boolean published(long videoId);

    record Snapshot(java.time.LocalDate playDate, long videoId, long pv, long uv) {
        String member() { return PlayStatsRedisStore.member(playDate, videoId); }
    }


    /**
     * Redis 中的累计值只增不减，使用 GREATEST 保证重复提交或乱序提交不会回退。
     */
    @Insert("""
            <script>
            INSERT INTO video_play_daily (
                play_date,
                video_id,
                play_count,
                viewer_count
            )
            VALUES
            <foreach collection="snapshots" item="item" separator=",">
                (
                    #{item.playDate},
                    #{item.videoId},
                    #{item.pv},
                    #{item.uv}
                )
            </foreach>
            AS incoming
            ON DUPLICATE KEY UPDATE
                play_count = GREATEST(
                    video_play_daily.play_count,
                    incoming.play_count
                ),
                viewer_count = GREATEST(
                    video_play_daily.viewer_count,
                    incoming.viewer_count
                )
            </script>
            """)
    int upsert(@Param("snapshots") List<Snapshot> snapshots);
}
