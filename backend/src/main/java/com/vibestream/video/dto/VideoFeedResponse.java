package com.vibestream.video.dto;

import java.time.Instant;
import java.util.List;

public record VideoFeedResponse(
        List<Item> items,
        boolean hasMore,
        Next next
) {

    public record Item(
            String id,
            String caption,
            Author author,
            String coverUrl,
            Long durationMs,
            Instant publishedAt,
            String playbackUrl,
            Instant playbackExpiresAt,
            Long likeCount,
            Long favoriteCount,
            Long commentCount
    ) {
    }

    public record Author(
            String id,
            String nickname,
            String avatarUrl
    ) {
    }

    public record Next(
            Instant lastPublishedAt,
            String lastId
    ) {
    }
}
