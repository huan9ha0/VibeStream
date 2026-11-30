package com.vibestream.video.service;

import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.service.MediaUrlService;
import com.vibestream.video.dto.VideoFeedResponse;
import com.vibestream.video.mapper.videofeed.VideoFeedRow;
import com.vibestream.video.mapper.videofeed.VideoMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Service
@RequiredArgsConstructor
public class VideoFeedService {

    private static final int PAGE_SIZE = 5;

    private final VideoMapper videoMapper;
    private final MediaUrlService mediaUrlService;

    public VideoFeedResponse getFeed(Instant lastPublishedAt, Long lastId) {

        // 两个翻页参数必须同时提供，或者同时不提供
        if ((lastPublishedAt == null) != (lastId == null)) {
            throw new InvalidArgumentException("翻页时间和视频ID必须同时提供");
        }
        if (lastId != null && lastId <= 0) {
            throw new InvalidArgumentException("视频ID必须大于0");
        }

        // 数据库中的时间按 UTC 存储
        LocalDateTime databaseTime = lastPublishedAt == null
                ? null
                : LocalDateTime.ofInstant(lastPublishedAt, ZoneOffset.UTC);

        List<VideoFeedRow> rows =
                videoMapper.selectFeed(databaseTime, lastId);

        boolean hasMore = rows.size() > PAGE_SIZE;

        // 只给实际返回的 5 条视频生成地址
        List<VideoFeedResponse.Item> items = rows.stream()
                .limit(PAGE_SIZE)
                .map(this::toItem)
                .toList();

        VideoFeedResponse.Next next = null;

        if (hasMore) {
            VideoFeedRow last = rows.get(PAGE_SIZE - 1);
            next = new VideoFeedResponse.Next(
                    last.getPublishedAt().toInstant(ZoneOffset.UTC),
                    last.getId().toString()
            );
        }

        return new VideoFeedResponse(items, hasMore, next);
    }

    private VideoFeedResponse.Item toItem(VideoFeedRow row) {

        var playback = mediaUrlService.createReadUrl(
                row.getVideoBucket(),
                row.getVideoObjectKey()
        );

        String avatarUrl = imageUrl(
                row.getAvatarBucket(),
                row.getAvatarObjectKey(),
                "/images/default-avatar.png"
        );

        String coverUrl = imageUrl(
                row.getCoverBucket(),
                row.getCoverObjectKey(),
                "/images/default-cover.png"
        );

        var author = new VideoFeedResponse.Author(
                row.getAuthorId().toString(),
                row.getAuthorNickname(),
                avatarUrl
        );

        return new VideoFeedResponse.Item(
                row.getId().toString(),
                row.getCaption(),
                author,
                coverUrl,
                row.getDurationMs(),
                row.getPublishedAt().toInstant(ZoneOffset.UTC),
                playback.url(),
                playback.expiresAt(),
                row.getLikeCount(),
                row.getFavoriteCount(),
                row.getCommentCount()
        );
    }

    private String imageUrl(
            String bucket,
            String objectKey,
            String defaultUrl) {

        if (bucket == null || objectKey == null) {
            return defaultUrl;
        }

        return mediaUrlService.createReadUrl(bucket, objectKey).url();
    }
}
