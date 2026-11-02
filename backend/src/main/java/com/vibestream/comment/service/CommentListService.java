package com.vibestream.comment.service;

import com.vibestream.comment.dto.CommentPage;
import com.vibestream.comment.mapper.CommentListMapper;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.service.MediaUrlService;
import com.vibestream.video.mapper.videofeed.VideoMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneOffset;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CommentListService {
    private final VideoMapper videos;
    private final CommentListMapper comments;
    private final MediaUrlService media;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CommentPage list(long videoId, String sort, int limit, String token) {
        if (videoId <= 0 || limit < 1 || limit > 50 || !("latest".equals(sort) || "hot".equals(sort))) {
            throw new InvalidArgumentException("视频编号、评论排序或分页数量不合法");
        }
        CommentCursor last = CommentCursor.decode(token, videoId, sort);
        if (videos.selectPublishedIds(List.of(videoId)).isEmpty()) {
            throw CommentListException.videoNotFound();
        }
        var rows = comments.list(videoId, "hot".equals(sort), last == null ? null : last.likes(),
                last == null ? null : last.time(), last == null ? null : last.id(), limit + 1);
        boolean more = rows.size() > limit;
        String next = null;
        if (more) {
            var tail = rows.get(limit - 1);
            next = new CommentCursor(tail.likeCount(), tail.createdAt(), tail.id()).encode(videoId, sort);
        }
        return new CommentPage(rows.stream().limit(limit).map(this::toItem).toList(), more, next);
    }

    private CommentPage.Item toItem(CommentListMapper.Row row) {
        String avatar = row.bucket() == null || row.objectKey() == null ? "/images/default-avatar.png"
                : media.createReadUrl(row.bucket(), row.objectKey()).url();
        var author = new CommentPage.Author(Long.toString(row.authorId()), row.nickname(), avatar);
        return new CommentPage.Item(Long.toString(row.id()), row.content(),
                row.createdAt().toInstant(ZoneOffset.UTC), author, row.likeCount(), row.replyCount());
    }
}
