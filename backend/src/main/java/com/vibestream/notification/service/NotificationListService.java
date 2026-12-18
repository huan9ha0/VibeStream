package com.vibestream.notification.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.notification.mapper.NotificationMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

@Service
@RequiredArgsConstructor
public class NotificationListService {
    private final NotificationMapper notifications;
    private final org.springframework.context.ApplicationEventPublisher changes;
    private static final int PAGE_SIZE = 20;

    public record Position(String userId, String lastSeq, String readSeq) {}

    public Position position(long owner) {
        var current = notifications.position(owner);
        return new Position(Long.toString(owner), current == null ? "0" : Long.toString(current.lastSeq()),
                current == null ? "0" : Long.toString(current.readSeq()));
    }

    public record Page(List<Item> items, String nextCursor, boolean hasMore) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(String seq, String type, String message, String taskId, String videoId, Instant createdAt) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Page open(long userId) {
        notifications.ensureState(userId);
        long cutoff = notifications.lockLastSeq(userId);
        notifications.markOpened(userId, cutoff);
        changes.publishEvent(new NotificationChange(userId, cutoff, true, null));
        return page(userId, cutoff, cutoff);
    }

    public Page next(long userId, String cursor) {
        if (cursor == null || cursor.length() > 62) throw invalidCursor();
        String[] parts = cursor.split(":", -1);
        if (parts.length != 3 || !Long.toString(userId).equals(parts[0])) throw invalidCursor();
        long cutoff;
        long before;
        try {
            cutoff = Long.parseLong(parts[1]);
            before = Long.parseLong(parts[2]);
        } catch (NumberFormatException e) {
            throw invalidCursor();
        }
        if (before <= 1 || before > cutoff) throw invalidCursor();
        Long opened = notifications.readSeq(userId);
        if (opened == null || cutoff > opened) throw invalidCursor();
        return page(userId, cutoff, before - 1);
    }

    private Page page(long userId, long cutoff, long upper) {
        var rows = notifications.list(userId, upper);
        boolean hasMore = rows.size() > PAGE_SIZE;
        var items = rows.stream().limit(PAGE_SIZE).map(this::item).toList();
        String next = hasMore ? userId + ":" + cutoff + ":" + items.getLast().seq() : null;
        return new Page(items, next, hasMore);
    }

    private Item item(NotificationMapper.ItemRow row) {
        boolean success = "VIDEO_PUBLISHED".equals(row.type());
        return new Item(Long.toString(row.seq()), row.type(), message(row.type(), row.errorCode()),
                success || row.taskId() == null ? null : row.taskId().toString(),
                row.videoId() == null ? null : row.videoId().toString(), row.createdAt().toInstant(ZoneOffset.UTC));
    }

    static String message(String type, String code) {
        return "VIDEO_PUBLISHED".equals(type) ? "作品已发布" : switch (code == null ? "" : code) {
            case "MEDIA_INVALID" -> "投稿失败，视频文件无效";
            case "MEDIA_TYPE_UNSUPPORTED" -> "投稿失败，视频编码不受支持";
            case "FILE_TOO_LARGE" -> "投稿失败，视频超过大小限制";
            case "STORAGE_UNAVAILABLE" -> "投稿失败，视频存储暂不可用";
            case "SERVICE_UNAVAILABLE" -> "投稿失败，媒体处理服务暂不可用";
            default -> "投稿处理失败";
        };
    }

    private InvalidArgumentException invalidCursor() {
        return new InvalidArgumentException("通知分页位置无效，请重新打开列表");
    }
}
