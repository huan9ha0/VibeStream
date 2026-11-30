package com.vibestream.comment.service;

import com.vibestream.comment.dto.CommentPage;
import com.vibestream.comment.cache.HotCommentCacheService;
import com.vibestream.comment.mapper.CommentListMapper;
import com.vibestream.comment.mapper.ReplyMapper;
import com.vibestream.common.exception.InvalidArgumentException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneOffset;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CommentListService {
    private static final int PAGE_SIZE = 20;
    private final CommentListMapper comments;
    private final CommentAuthors authors;
    private final ReplyMapper replies;
    private final HotCommentCacheService hotCache;
    private final PlatformTransactionManager transactionManager;

    public CommentPage list(long videoId, String sort, String token, boolean includeCommentCount) {
        if (videoId <= 0 || !("latest".equals(sort) || "hot".equals(sort))) {
            throw new InvalidArgumentException("视频编号或评论排序不合法");
        }
        CommentCursor last = CommentCursor.decode(token, videoId, sort);
        if (token != null && includeCommentCount) throw new InvalidArgumentException("翻页不需要查询评论总数");

        List<CommentListMapper.Row> rows;
        Long count = null;
        if ("hot".equals(sort) && last == null) {
            // 缓存与锁等待在事务外；命中时无需查询数据库。
            var entry = hotCache.get(videoId);
            if (!entry.videoExists()) throw CommentException.videoNotFound();
            rows = entry.rows();
            if (includeCommentCount) {
                count = comments.publishedVideoCount(videoId);
                if (count == null) throw CommentException.videoNotFound();
            }
        } else {
            var result = loadFromDatabase(videoId, sort, last);
            rows = result.rows();
            if (includeCommentCount) count = result.commentCount();
        }
        return buildPage(videoId, sort, rows, count);
    }

    private record QueryResult(List<CommentListMapper.Row> rows, long commentCount) {}

    private QueryResult loadFromDatabase(long videoId, String sort, CommentCursor last) {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return transaction.execute(status -> {
            Long count = comments.publishedVideoCount(videoId);
            if (count == null) throw CommentException.videoNotFound();
            var rows = comments.list(videoId, "hot".equals(sort), last == null ? null : last.likes(),
                    last == null ? null : last.time(), last == null ? null : last.id(), PAGE_SIZE + 1);
            return new QueryResult(rows, count);
        });
    }

    private CommentPage buildPage(long videoId, String sort, List<CommentListMapper.Row> rows, Long count) {
        String next = null;
        if (rows.size() > PAGE_SIZE) {
            var tail = rows.get(PAGE_SIZE - 1);
            next = new CommentCursor(tail.likeCount(), tail.createdAt(), tail.id()).encode(videoId, sort);
        }
        var items = rows.stream().limit(PAGE_SIZE).map(this::toItem).toList();
        return new CommentPage(items, next, count);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CommentPage.Replies replies(long root, String token) {
        if (root <= 0) throw new InvalidArgumentException("评论编号必须大于零");
        var last = CommentCursor.decode(token, root, "replies");
        if (replies.visibleRoot(root) == null) throw CommentException.commentNotFound();
        var rows = replies.page(root, last == null ? null : last.time(), last == null ? null : last.id());
        String next = null;
        if (rows.size() > 10) {
            var tail = rows.get(9);
            next = new CommentCursor(0, tail.createdAt(), tail.id()).encode(root, "replies");
        }
        var items = rows.stream().limit(10).map(r -> new CommentPage.Item(Long.toString(r.id()),
                r.content(), r.createdAt().toInstant(ZoneOffset.UTC),
                authors.view(r.authorId(), r.nickname(), r.bucket(), r.objectKey()), r.likeCount(), 0,
                r.replyToNickname(), r.replyToCommentId())).toList();
        return new CommentPage.Replies(items, next);
    }

    private CommentPage.Item toItem(CommentListMapper.Row row) {
        var author = authors.view(row.authorId(), row.nickname(), row.bucket(), row.objectKey());
        return new CommentPage.Item(Long.toString(row.id()), row.content(),
                row.createdAt().toInstant(ZoneOffset.UTC), author, row.likeCount(), row.replyCount(), null, null);
    }
}
