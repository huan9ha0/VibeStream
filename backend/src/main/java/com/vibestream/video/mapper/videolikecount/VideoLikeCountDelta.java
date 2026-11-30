package com.vibestream.video.mapper.videolikecount;

public record VideoLikeCountDelta(
        Long videoId,
        Integer partitionId,
        long delta
) {
}
