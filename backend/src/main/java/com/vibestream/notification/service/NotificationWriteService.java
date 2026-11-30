package com.vibestream.notification.service;

import com.vibestream.notification.mapper.NotificationMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class NotificationWriteService {
    private final NotificationMapper notifications;
    private final org.springframework.context.ApplicationEventPublisher changes;

    public record WriteResult(long seq, boolean created) {}

    public WriteResult videoPublished(long userId, long taskId, long resultVersion, long videoId) {
        if (videoId <= 0) throw new IllegalArgumentException("作品编号无效");
        return save(userId, taskId, resultVersion, "VIDEO_PUBLISHED", videoId, null);
    }

    public WriteResult videoProcessingFailed(long userId, long taskId, long resultVersion, String errorCode) {
        if (errorCode == null || errorCode.isBlank() || errorCode.length() > 64) {
            throw new IllegalArgumentException("处理失败通知需要有效错误码");
        }
        return save(userId, taskId, resultVersion, "VIDEO_PROCESSING_FAILED", null, errorCode);
    }

    private WriteResult save(long userId, long taskId, long resultVersion, String type,
                             Long videoId, String errorCode) {
        if (userId <= 0 || taskId <= 0 || resultVersion < 0) {
            throw new IllegalArgumentException("通知来源无效");
        }
        String sourceKey = "upload:" + taskId + ":version:" + resultVersion + ":" + type;
        notifications.ensureState(userId);
        long lastSeq = notifications.lockLastSeq(userId);
        var existing = notifications.findResult(userId, sourceKey);
        if (existing != null) {
            if (!Objects.equals(existing.videoId(), videoId) || !Objects.equals(existing.errorCode(), errorCode)) {
                throw new IllegalStateException("同一投稿结果对应的通知内容不一致");
            }
            return new WriteResult(existing.seq(), false);
        }

        long seq = Math.incrementExact(lastSeq);
        if (notifications.insert(userId, seq, type, sourceKey, taskId, videoId, errorCode) != 1
                || notifications.advance(userId, seq) != 1) {
            throw new IllegalStateException("投稿结果通知写入失败");
        }
        changes.publishEvent(new NotificationEvents.Change(userId, seq, false,
                NotificationListService.message(type, errorCode)));
        return new WriteResult(seq, true);
    }
}
