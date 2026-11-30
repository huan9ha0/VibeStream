package com.vibestream.video.service;

import com.vibestream.user.exception.AccountDisabledException;
import com.vibestream.comment.cache.HotCommentCacheInvalidator;
import com.vibestream.video.mapper.VideoDeletionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class VideoDeletionService {

    private final VideoDeletionMapper videoDeletionMapper;
    private final HotCommentCacheInvalidator cacheInvalidator;

    @Transactional
    public boolean delete(long userId, long videoId) {
        Integer userStatus = videoDeletionMapper.lockUserStatus(userId);
        if (!Integer.valueOf(0).equals(userStatus)) {
            throw new AccountDisabledException();
        }

        if (videoId <= 0) {
            return false;
        }

        VideoDeletionMapper.Target video = videoDeletionMapper.lockVideo(videoId);
        if (video == null || video.authorId() != userId) {
            return false;
        }
        if (video.status() == 1) {
            cacheInvalidator.afterCommit(videoId);
            return true;
        }

        boolean deleted = videoDeletionMapper.markDeleted(videoId, userId) == 1;
        if (deleted) {
            cacheInvalidator.afterCommit(videoId);
        }
        return deleted;
    }
}
