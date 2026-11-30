package com.vibestream.video.service;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.user.exception.AccountDisabledException;
import com.vibestream.user.exception.UserNotFoundException;
import com.vibestream.video.exception.VideoNotFoundException;
import com.vibestream.video.mapper.FavoriteMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FavoriteService {

    private final FavoriteMapper favoriteMapper;

    @Transactional
    public void setFavorite(Long videoId, boolean shouldFavorite) {
        if (videoId == null || videoId <= 0) {
            throw new InvalidArgumentException("视频ID必须大于0");
        }
        Long userId = StpUtil.getLoginIdAsLong();

        // 共享锁避免同一账号收藏不同视频时互相串行，同时阻止账号停用检查穿透。
        Integer userStatus = favoriteMapper.lockUserStatus(userId);
        if (userStatus == null) {
            throw new UserNotFoundException("账号不存在");
        }
        if (userStatus != 0) {
            throw new AccountDisabledException();
        }

        // 视频行锁将关系变更和计数变更串行化，确保并发重复请求只更新一次计数。
        Integer videoStatus = favoriteMapper.lockVideoStatus(videoId);
        if (videoStatus == null || videoStatus != 0
                || favoriteMapper.selectVisibleVideoForShare(videoId) == null) {
            throw new VideoNotFoundException();
        }

        if (shouldFavorite) {
            if (!favoriteMapper.exists(userId, videoId)) {
                favoriteMapper.insert(userId, videoId);
                ensureCountChanged(videoId, 1);
            }
        } else if (favoriteMapper.delete(userId, videoId) == 1) {
            ensureCountChanged(videoId, -1);
        }
    }

    private void ensureCountChanged(Long videoId, int delta) {
        if (favoriteMapper.changeFavoriteCount(videoId, delta) != 1) {
            throw new IllegalStateException("视频收藏数与收藏关系不一致");
        }
    }
}
