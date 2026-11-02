package com.vibestream.comment.service;

import com.vibestream.comment.dto.CommentPage;
import com.vibestream.comment.mapper.CommentListMapper;
import com.vibestream.common.exception.InvalidArgumentException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneOffset;

@Service
@RequiredArgsConstructor
public class CommentListService {
    private final CommentListMapper comments;
    private final CommentAuthors authors;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CommentPage list(long videoId, String sort, int limit, String token, boolean includeCommentCount) {
        if (videoId <= 0 || limit < 1 || limit > 50 || !("latest".equals(sort) || "hot".equals(sort))) {
            throw new InvalidArgumentException("视频编号、评论排序或分页数量不合法");
        }
        CommentCursor last = CommentCursor.decode(token, videoId, sort);
        if (token != null && includeCommentCount) throw new InvalidArgumentException("翻页不需要查询评论总数");
        Long count = comments.publishedVideoCount(videoId);
        if (count == null) {
            throw CommentException.videoNotFound();
        }
        var rows = comments.list(videoId, "hot".equals(sort), last == null ? null : last.likes(),
                last == null ? null : last.time(), last == null ? null : last.id(), limit + 1);
        boolean more = rows.size() > limit;
        String next = null;
        if (more) {
            var tail = rows.get(limit - 1);
            next = new CommentCursor(tail.likeCount(), tail.createdAt(), tail.id()).encode(videoId, sort);
        }
        return new CommentPage(rows.stream().limit(limit).map(this::toItem).toList(), next, includeCommentCount ? count : null);
    }

    private CommentPage.Item toItem(CommentListMapper.Row row) {
        var author = authors.view(row.authorId(), row.nickname(), row.bucket(), row.objectKey());
        return new CommentPage.Item(Long.toString(row.id()), row.content(),
                row.createdAt().toInstant(ZoneOffset.UTC), author, row.likeCount(), row.replyCount());
    }
}
