package com.vibestream.notification.mapper;

import org.apache.ibatis.annotations.*;

@Mapper
public interface NotificationMapper {
    record Position(long lastSeq, long readSeq) {}

    @Select("SELECT last_seq AS lastSeq, read_seq AS readSeq FROM notification_state WHERE user_id = #{userId}")
    Position position(@Param("userId") long userId);

    record Result(long seq, Long videoId, String errorCode) {}

    @Insert("""
        INSERT INTO notification_state (user_id) VALUES (#{userId})
        ON DUPLICATE KEY UPDATE last_seq = last_seq
        """)
    void ensureState(@Param("userId") long userId);

    @Select("SELECT last_seq FROM notification_state WHERE user_id = #{userId} FOR UPDATE")
    long lockLastSeq(@Param("userId") long userId);

    @Select("""
        SELECT seq, video_id AS videoId, error_code AS errorCode FROM notification
        WHERE user_id = #{userId} AND source_key = #{sourceKey} FOR UPDATE
        """)
    Result findResult(@Param("userId") long userId, @Param("sourceKey") String sourceKey);

    @Insert("""
        INSERT INTO notification (user_id, seq, type, source_key, task_id, video_id, error_code)
        VALUES (#{userId}, #{seq}, #{type}, #{sourceKey}, #{taskId}, #{videoId}, #{errorCode})
        """)
    int insert(@Param("userId") long userId, @Param("seq") long seq,
               @Param("type") String type, @Param("sourceKey") String sourceKey,
               @Param("taskId") long taskId, @Param("videoId") Long videoId,
               @Param("errorCode") String errorCode);

    @Update("UPDATE notification_state SET last_seq = #{seq} WHERE user_id = #{userId}")
    int advance(@Param("userId") long userId, @Param("seq") long seq);

    record ItemRow(long seq, String type, Long taskId, Long videoId, String errorCode,
                   java.time.LocalDateTime createdAt) {}

    @Update("UPDATE notification_state SET read_seq = GREATEST(read_seq, #{cutoff}) WHERE user_id = #{userId}")
    void markOpened(@Param("userId") long userId, @Param("cutoff") long cutoff);

    @Select("SELECT read_seq FROM notification_state WHERE user_id = #{userId}")
    Long readSeq(@Param("userId") long userId);

    @Select("""
        SELECT seq, type, task_id AS taskId, video_id AS videoId, error_code AS errorCode,
               created_at AS createdAt
        FROM notification WHERE user_id = #{userId} AND seq <= #{upper}
        ORDER BY seq DESC LIMIT 21
        """)
    java.util.List<ItemRow> list(@Param("userId") long userId, @Param("upper") long upper);
}
