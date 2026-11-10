package com.vibestream.media.service;

import com.vibestream.media.exception.SubmissionException;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

@Service
public class UploadTaskEventService {
    private static final int MAX_PER_USER = 3;
    private static final int MAX_TOTAL = 200;
    private static final long TIMEOUT_MS = 120_000L;

    private final Map<Long, Set<Connection>> connections = new HashMap<>();
    private final Map<Long, Integer> userCounts = new HashMap<>();
    private int total;

    public static final class Connection {
        final long userId;
        final long taskId;
        final SseEmitter emitter;
        long lastVersion = -1;

        private Connection(long userId, long taskId) {
            this.userId = userId;
            this.taskId = taskId;
            this.emitter = new SseEmitter(TIMEOUT_MS);
        }

        public SseEmitter emitter() {
            return emitter;
        }
    }

    // 调用前必须完成登录及任务归属校验；此锁只保护内存登记，不执行网络发送。
    public synchronized Connection subscribe(long userId, long taskId) {
        int count = userCounts.getOrDefault(userId, 0);
        if (count >= MAX_PER_USER) {
            throw new SubmissionException(429, "TOO_MANY_CONNECTIONS", "打开的上传页面过多");
        }
        if (total >= MAX_TOTAL) {
            throw new SubmissionException(503, "BUSY", "通知连接繁忙，请稍后重试");
        }
        var connection = new Connection(userId, taskId);
        connection.emitter.onCompletion(() -> remove(connection));
        connection.emitter.onTimeout(() -> remove(connection));
        connection.emitter.onError(error -> remove(connection));
        connections.computeIfAbsent(taskId, key -> new HashSet<>()).add(connection);
        userCounts.put(userId, count + 1);
        total++;
        return connection;
    }

    // 多个生命周期回调可能先后发生，仅首次移除时扣减计数。
    public synchronized void remove(Connection connection) {
        var group = connections.get(connection.taskId);
        if (group == null || !group.remove(connection)) return;
        if (group.isEmpty()) connections.remove(connection.taskId);
        userCounts.computeIfPresent(connection.userId,
                (userId, count) -> count <= 1 ? null : count - 1);
        total--;
    }
}
