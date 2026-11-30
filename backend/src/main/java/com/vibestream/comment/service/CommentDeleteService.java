package com.vibestream.comment.service;

import com.vibestream.comment.mapper.CommentDeleteMapper;
import com.vibestream.comment.cache.HotCommentCacheInvalidator;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.user.mapper.AppUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CommentDeleteService {
    private final CommentDeleteMapper comments;
    private final AppUserMapper users;
    private final HotCommentCacheInvalidator cacheInvalidator;

    @Transactional
    public void delete(long actor, long id) {
        if (id <= 0) throw new InvalidArgumentException("评论编号必须为正数");
        var user = users.findProfileById(actor);
        if (user == null || !Integer.valueOf(0).equals(user.getStatus())) throw CommentException.accountDisabled();
        Long video = comments.lockOwnedVideo(id, actor);
        if (video == null) throw CommentException.commentNotFound();
        Long root = comments.lockRoot(id, actor, video);
        if (root == null) throw CommentException.commentNotFound();

        long removed = comments.removeOwned(id, actor, video);
        if (removed > 0) {
            if (root == id) removed += comments.removeReplies(root, video);
            if (comments.decrement(video, removed) != 1) throw new IllegalStateException("视频评论计数异常");
        }
        // 重复删除也尝试失效缓存，但不重复扣减计数。
        cacheInvalidator.afterCommit(video);
    }
}
