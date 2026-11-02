package com.vibestream.comment.service;

import com.vibestream.comment.mapper.CommentLikeMapper;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.user.mapper.AppUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CommentLikeService {
    private final CommentLikeMapper likes;
    private final AppUserMapper users;

    public record Result(String commentId, boolean liked, long likeCount) {}
    public record ViewerStates(List<CommentLikeMapper.State> items) {}

    public ViewerStates states(long userId, List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 50 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new InvalidArgumentException("需要 1 至 50 个有效的评论编号");
        }
        return new ViewerStates(likes.states(userId, ids.stream().distinct().toList()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result change(long userId, long id, boolean desired) {
        if (id <= 0) throw new InvalidArgumentException("评论编号必须为正数");
        var actor = users.findProfileById(userId);
        if (actor == null || !Integer.valueOf(0).equals(actor.getStatus())) throw CommentException.accountDisabled();
        // 视频共享锁与删除互斥，同一视频的不同评论仍可分别加锁。
        Long videoId = likes.lockVisibleVideo(id);
        Long count = videoId == null ? null : likes.lockCount(id, videoId);
        if (count == null) throw CommentException.commentNotFound();
        if (desired != likes.liked(userId, id)) {
            int delta = desired ? 1 : -1;
            int changed = desired ? likes.insert(userId, id) : likes.delete(userId, id);
            if (changed != 1 || likes.adjust(id, delta) != 1) throw new IllegalStateException("更新评论点赞失败");
            count += delta;
        }
        return new Result(Long.toString(id), desired, count);
    }
}
