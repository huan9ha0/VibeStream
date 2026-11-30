package com.vibestream.media.mapper;

import org.apache.ibatis.annotations.*;

@Mapper
public interface MediaWorkMapper {
    record Job(long id, long owner, String bucket, String objectKey, String etag, String name,
               long size, String caption, long version, int attempts, boolean expired, String traceId) {}

    // 只领取已提交文案的任务。过期执行者的版本在重新领取时失效。
    String SELECT_JOB = """
        SELECT id,user_id AS owner,bucket,object_key AS objectKey,source_etag AS etag,
               file_name AS name,expected_size AS size,caption,state_version AS version,
               attempt_count AS attempts,(expires_at <= UTC_TIMESTAMP(3)) AS expired,
               trace_id AS traceId
        FROM video_upload_task WHERE caption IS NOT NULL
        """;

    @Select(SELECT_JOB + """
        AND status='QUEUED' AND next_attempt_at<=UTC_TIMESTAMP(3)
        ORDER BY next_attempt_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
        """)
    Job queued();

    @Select(SELECT_JOB + """
        AND status='PROCESSING' AND lease_until<=UTC_TIMESTAMP(3)
        ORDER BY lease_until,id LIMIT 1 FOR UPDATE SKIP LOCKED
        """)
    Job abandoned();

    @Update("""
        UPDATE video_upload_task SET status='PROCESSING',state_version=state_version+1,
          attempt_count=attempt_count+1,lease_until=UTC_TIMESTAMP(3)+INTERVAL 60 SECOND,
          next_attempt_at=NULL,error_code=NULL WHERE id=#{id} AND state_version=#{version}
        """)
    int claim(Job job);

    String OWNED = " WHERE id=#{id} AND state_version=#{version} AND status='PROCESSING' "
            + "AND lease_until>UTC_TIMESTAMP(3) AND expires_at>UTC_TIMESTAMP(3)";

    @Update("UPDATE video_upload_task SET lease_until=UTC_TIMESTAMP(3)+INTERVAL 60 SECOND" + OWNED)
    int renew(@Param("id") long id,@Param("version") long version);

    @Update("""
        UPDATE video_upload_task SET status='PUBLISHED',state_version=state_version+1,
          lease_until=NULL,expires_at=NULL,video_id=#{video},video_file_id=#{file},cover_file_id=#{cover}
        """ + OWNED)
    int published(@Param("id") long id,@Param("version") long version,@Param("video") long video,
                  @Param("file") long file,@Param("cover") long cover);

    @Update("""
        UPDATE video_upload_task SET status='QUEUED',state_version=state_version+1,
          lease_until=NULL,next_attempt_at=UTC_TIMESTAMP(3)+INTERVAL 10 SECOND,error_code=#{code}
        """ + OWNED)
    int retry(@Param("id") long id,@Param("version") long version,@Param("code") String code);

    @Update("""
        UPDATE video_upload_task SET status='FAILED',state_version=state_version+1,
          lease_until=NULL,next_attempt_at=NULL,error_code=#{code}
        """ + OWNED)
    int failed(@Param("id") long id,@Param("version") long version,@Param("code") String code);

    // 仅在 领取查询已锁住且耗尽预算或到期的同一事务内调用。
    @Update("""
        UPDATE video_upload_task SET status='FAILED',state_version=state_version+1,
          lease_until=NULL,next_attempt_at=NULL,error_code=#{code}
        WHERE id=#{id} AND state_version=#{version}
        """)
    int exhausted(@Param("id") long id,@Param("version") long version,@Param("code") String code);
}
