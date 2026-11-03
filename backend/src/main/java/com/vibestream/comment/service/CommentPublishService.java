package com.vibestream.comment.service;

import com.vibestream.comment.dto.CommentPage;
import com.vibestream.comment.mapper.CommentWriteMapper;
import com.vibestream.comment.mapper.ReplyMapper;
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
    private final ReplyMapper replies;

    @Transactional
    public CommentPage.Item publish(long videoId, long userId, String rawContent, Long targetId) {
        if (videoId <= 0) throw new InvalidArgumentException("视频编号必须大于零");
        String content = rawContent.strip();
        int length = content.codePointCount(0, content.length());
        if (length < 1 || length > 300) throw new InvalidArgumentException("评论正文须为 1 至 300 个字符");

        var user = comments.findActiveAuthor(userId);
        if (user == null) throw CommentException.accountDisabled();
        var author = authors.view(user.id(), user.nickname(), user.bucket(), user.objectKey());

        if (comments.lockPublishedVideo(videoId) == null) throw CommentException.videoNotFound();

        var target = targetId == null ? null : replies.lockTarget(videoId, targetId);
        if (targetId != null && target == null) throw CommentException.commentNotFound();
        var time = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        var row = new CommentWriteMapper.NewComment(videoId, userId, content, time, target == null ? null : target.rootId(), targetId);
        if (comments.insertComment(row) != 1 || row.getId() == null || comments.incrementCount(videoId) != 1) {
            throw new IllegalStateException("发表评论未完整写入");
        }
        return new CommentPage.Item(row.getId().toString(), content, time.toInstant(ZoneOffset.UTC), author, 0, 0,
                target == null ? null : target.nickname(), targetId == null ? null : targetId.toString());
    }
}
