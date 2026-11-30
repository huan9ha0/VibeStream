package com.vibestream.video.mapper.videofeed;

import lombok.Data;
import java.time.LocalDateTime;

@Data
public class VideoFeedRow {

    private Long id;
    private String caption;
    private LocalDateTime publishedAt;
    private Long durationMs;

    private Long likeCount;
    private Long favoriteCount;
    private Long commentCount;

    private Long authorId;
    private String authorNickname;

    private String videoBucket;
    private String videoObjectKey;

    private String coverBucket;
    private String coverObjectKey;

    private String avatarBucket;
    private String avatarObjectKey;
}