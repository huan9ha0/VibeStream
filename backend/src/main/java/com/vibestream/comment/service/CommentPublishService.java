package com.vibestream.comment.service;

import com.vibestream.comment.dto.CommentPage;
import com.vibestream.comment.dto.PublishedComment;
import com.vibestream.comment.mapper.CommentWriteMapper;
import com.vibestream.common.exception.InvalidArgumentException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

@Service
@RequiredArgsConstructor
public class CommentPublishService {
    private final CommentWriteMapper comments;
    private final CommentAuthors authors;

    @Transactional
    public PublishedComment publish(long videoId, long userId, String rawContent) {
        if (videoId <= 0) throw new InvalidArgumentException("视频编号必须大于零");
        String content = rawContent.strip();
        int length = content.codePointCount(0, content.length());
        if (length < 1 || length > 300) throw new InvalidArgumentException("评论正文须为 1 至 300 个字符");

        var user = comments.findActiveAuthor(userId);
        if (user == null) throw CommentException.accountDisabled();
        var author = authors.view(user.id(), user.nickname(), user.bucket(), user.objectKey());

        Long count = comments.lockPublishedCount(videoId);
        if (count == null) throw CommentException.videoNotFound();

        var time = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        var row = new CommentWriteMapper.NewComment(videoId, userId, content, time);
        if (comments.insertRoot(row) != 1 || row.getId() == null || comments.incrementCount(videoId) != 1) {
            throw new IllegalStateException("发表评论未完整写入");
        }
        var item = new CommentPage.Item(row.getId().toString(), content, time.toInstant(ZoneOffset.UTC), author, 0, 0);
        return new PublishedComment(item, count + 1, null);
    }
}
