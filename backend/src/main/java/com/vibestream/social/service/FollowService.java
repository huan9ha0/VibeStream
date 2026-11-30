package com.vibestream.social.service;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.social.exception.CannotFollowSelfException;
import com.vibestream.social.exception.UserUnavailableException;
import com.vibestream.social.mapper.FollowMapper;
import com.vibestream.user.exception.AccountDisabledException;
import com.vibestream.user.exception.UserNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FollowService {

    private final FollowMapper followMapper;

    public boolean isFollowing(Long targetUserId) {
        validateUserId(targetUserId);
        Long currentUserId = StpUtil.getLoginIdAsLong();
        Boolean following = followMapper.followingTarget(currentUserId, targetUserId);
        if (following == null) throw new UserNotFoundException("用户不存在");
        return following;
    }

    @Transactional
    public void setFollowing(Long targetUserId, boolean following) {
        setRelation(targetUserId, following, false);
    }

    @Transactional
    public void removeFollower(Long followerUserId) {
        setRelation(followerUserId, false, true);
    }

    private void setRelation(Long targetUserId, boolean following, boolean reverse) {
        validateUserId(targetUserId);
        Long currentUserId = StpUtil.getLoginIdAsLong();
        if (following && currentUserId.equals(targetUserId)) {
            throw new CannotFollowSelfException();
        }

        // 用共享锁固定账号状态；不同用户关注同一作者时可以同时写各自的关系行。
        Long firstId = Math.min(currentUserId, targetUserId);
        Long secondId = Math.max(currentUserId, targetUserId);
        Integer firstStatus = followMapper.lockUserStatus(firstId);
        Integer secondStatus = firstId.equals(secondId) ? firstStatus : followMapper.lockUserStatus(secondId);

        Integer currentStatus = currentUserId.equals(firstId) ? firstStatus : secondStatus;
        Integer targetStatus = targetUserId.equals(firstId) ? firstStatus : secondStatus;
        if (currentStatus == null) {
            throw new UserNotFoundException("账号不存在");
        }
        if (currentStatus != 0) {
            throw new AccountDisabledException();
        }
        if (targetStatus == null) {
            throw new UserNotFoundException("用户不存在");
        }
        if (following && targetStatus != 0) {
            throw new UserUnavailableException();
        }

        if (following) {
            followMapper.insert(currentUserId, targetUserId);
        } else {
            // 允许对停用目标清理历史关系；重复 DELETE 也保持成功。
            followMapper.delete(reverse ? targetUserId : currentUserId,
                    reverse ? currentUserId : targetUserId);
        }
    }

    private void validateUserId(Long userId) {
        if (userId == null || userId <= 0) {
            throw new InvalidArgumentException("用户编号无效");
        }
    }
}
