package com.vibestream.video.mapper.videolikecount;

import lombok.Data;

/** 计数桶：delta 是「尚未汇总到 video.like_count 的净增量」，可正可负。 */
@Data
public class VideoLikeCountBucket {

    private Long videoId;
    private Integer partitionId;
    private Long delta;
    private Integer dirty;
}
