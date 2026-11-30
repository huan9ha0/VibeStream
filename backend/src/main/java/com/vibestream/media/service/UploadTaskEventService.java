package com.vibestream.media.service;

import com.vibestream.media.dto.UploadTaskEvent;
import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.VideoUploadTaskMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Service
@RequiredArgsConstructor
public class UploadTaskEventService {
    @org.springframework.beans.factory.annotation.Value("${vibestream.jobs.media-enabled:true}")
    private boolean mediaJobsEnabled = true;
    private static final int MAX_TOTAL = 200;
    private static final long TIMEOUT_MS = 120_000L;
    private final VideoUploadTaskMapper tasks;
    private final VideoUploadTaskService taskService;
    private final Map<Long, Connection> connections = new HashMap<>();

    static final class Connection {
        final long taskId;
        final SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        final AtomicBoolean closed = new AtomicBoolean();
        final long openedAt = System.nanoTime();
        long lastVersion = -1;
        Connection(long taskId) { this.taskId = taskId; }
    }

    public SseEmitter subscribe(long userId, long taskId) {
        owned(userId, taskId); // 先验证归属，不能替换别人的连接。
        var connection = register(taskId);
        try {
            // 登记后再查一次，避免读取快照和登记之间漏掉状态变化。
            var task = owned(userId, taskId);
            send(connection, task.getStateVersion(), taskService.event(task));
            return connection.emitter;
        } catch (RuntimeException exception) {
            close(connection);
            throw exception;
        }
    }

    private VideoUploadTaskMapper.Task owned(long userId, long taskId) {
        var task = tasks.findOwned(userId, taskId);
        if (task == null) throw new SubmissionException(404, "UPLOAD_TASK_NOT_FOUND", "上传任务不存在");
        return task;
    }

    Connection register(long taskId) {
        var connection = new Connection(taskId);
        connection.emitter.onCompletion(() -> remove(connection));
        connection.emitter.onError(error -> remove(connection));
        connection.emitter.onTimeout(() -> close(connection));
        Connection previous;
        synchronized (this) {
            if (!connections.containsKey(taskId) && connections.size() >= MAX_TOTAL) {
                throw new SubmissionException(503, "BUSY", "通知连接繁忙，请稍后重试");
            }
            previous = connections.put(taskId, connection);
            if (previous != null) previous.closed.set(true);
        }
        if (previous != null) {
            synchronized (previous) {
                try {
                    previous.emitter.send(SseEmitter.event().name("replaced").data("连接已被新页面替换"));
                } catch (IOException | IllegalStateException ignored) {
                    // 旧连接可能已经断开，不影响新连接。
                } finally {
                    previous.emitter.complete();
                }
            }
        }
        return connection;
    }

    // 后台必须在数据库事务提交后调用；这里只发送已经提交的状态。
    public void publish(long taskId, long version, UploadTaskEvent event) {
        Connection connection;
        synchronized (this) { connection = connections.get(taskId); }
        if (connection != null) send(connection, version, event);
    }

    void send(Connection connection, long version, UploadTaskEvent event) {
        synchronized (connection) {
            if (connection.closed.get() || version <= connection.lastVersion) return;
            try {
                connection.emitter.send(SseEmitter.event().name("task")
                        .id(Long.toString(version)).data(event));
                connection.lastVersion = version;
                if (isTerminal(event.status())) close(connection);
            } catch (IOException | IllegalStateException exception) {
                close(connection);
            }
        }
    }

    // complete 已提交；通知失败不能把成功的业务响应改成失败。
    public void refresh(long userId, long taskId) {
        synchronized (this) { if (!connections.containsKey(taskId)) return; }
        try {
            var task = owned(userId, taskId);
            publish(taskId, task.getStateVersion(), taskService.event(task));
        } catch (RuntimeException exception) {
            log.warn("上传任务通知失败 taskId={}，重连将重新读取状态", taskId, exception);
        }
    }

    @Scheduled(fixedDelay=15000)
    public void heartbeat() {
        if (!mediaJobsEnabled) return;
        for (var connection : snapshot()) {
            synchronized (connection) {
                if (connection.closed.get()) continue;
                if (System.nanoTime() - connection.openedAt >= TIMEOUT_MS * 1_000_000L) {
                    close(connection);
                    continue;
                }
                try {
                    connection.emitter.send(SseEmitter.event().comment("heartbeat"));
                } catch (IOException | IllegalStateException exception) {
                    close(connection);
                }
            }
        }
    }

    synchronized List<Connection> snapshot() { return List.copyOf(connections.values()); }

    synchronized void remove(Connection connection) {
        connection.closed.set(true);
        connections.remove(connection.taskId, connection); // 旧回调不能删除新连接。
    }

    private void close(Connection connection) {
        remove(connection);
        connection.emitter.complete();
    }

    private boolean isTerminal(String status) {
        return "READY".equals(status) || "FAILED".equals(status)
                || "CANCELLED".equals(status) || "EXPIRED".equals(status);
    }

    @PreDestroy
    public void shutdown() { snapshot().forEach(this::close); }
}
