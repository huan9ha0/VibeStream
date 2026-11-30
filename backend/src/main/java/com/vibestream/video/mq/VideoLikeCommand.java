package com.vibestream.video.mq;

public record VideoLikeCommand(
        String operationId,
        Long userId,
        Long videoId,
        Boolean liked,
        Long version
) {
}
