package com.vibestream.notification.service;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.vibestream.notification.mapper.NotificationMapper;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

@Service
@RequiredArgsConstructor
public class NotificationEvents {
    record Change(long userId, long seq, boolean opened, String message) {}
    public record Badge(boolean hasUnread) {}
    public record Notice(String seq, String message) {}

    private final NotificationMapper notifications;
    private final Map<Long, Set<Client>> clients = new HashMap<>();
    private int total;

    private static class Client {
        final long owner;
        final SseEmitter emitter = new SseEmitter(120_000L);
        final BlockingQueue<Change> queue = new ArrayBlockingQueue<>(32);
        volatile boolean closed;
        volatile Thread writer;
        Client(long owner) { this.owner = owner; }
        void stop() {
            closed = true;
            var thread = writer;
            if (thread != null) thread.interrupt();
        }
    }

    public SseEmitter subscribe(long owner) {
        Client c = new Client(owner);
        synchronized (this) {
            var existing = clients.get(owner);
            if (existing != null && existing.size() >= 8) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
            if (total >= 200) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            clients.computeIfAbsent(owner, id -> new HashSet<>()).add(c);
            total++;
        }
        c.emitter.onCompletion(c::stop);
        c.emitter.onTimeout(c::stop);
        c.emitter.onError(error -> c.stop());
        try {
            var position = notifications.position(owner);
            c.writer = Thread.ofVirtual().unstarted(() -> write(c, position));
            c.writer.start();
            return c.emitter;
        } catch (RuntimeException e) {
            remove(c);
            throw e;
        }
    }

    @TransactionalEventListener
    public synchronized void afterCommit(Change change) {
        var group = clients.get(change.userId());
        if (group == null) return;
        for (Client c : group) {
            if (!c.closed && !c.queue.offer(change)) c.stop();
        }
    }

    private void write(Client c, NotificationMapper.Position initial) {
        long last = initial == null ? 0 : initial.lastSeq();
        long read = initial == null ? 0 : initial.readSeq();
        long historical = last;
        try {
            boolean badge = last > read;
            send(c, "badge", new Badge(badge));
            while (!c.closed) {
                var change = c.queue.poll(15, TimeUnit.SECONDS);
                if (change == null) {
                    c.emitter.send(SseEmitter.event().comment("heartbeat"));
                    continue;
                }
                // 两个位置都只前进，迟到的已读事件不能清除更新的红点。
                last = Math.max(last, change.seq());
                if (change.opened()) read = Math.max(read, change.seq());
                else if (change.seq() > historical) {
                    send(c, "notification", new Notice(Long.toString(change.seq()), change.message()));
                }
                if (badge != (last > read)) {
                    badge = last > read;
                    send(c, "badge", new Badge(badge));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | IllegalStateException disconnected) {
            // 下次连接从已提交的位置恢复红点。
        } finally {
            remove(c);
            c.emitter.complete();
        }
    }

    private void send(Client c, String name, Object data) throws IOException {
        c.emitter.send(SseEmitter.event().name(name).data(data));
    }

    private synchronized void remove(Client c) {
        var group = clients.get(c.owner);
        if (group != null && group.remove(c)) {
            total--;
            if (group.isEmpty()) clients.remove(c.owner);
        }
    }

    @PreDestroy
    public synchronized void shutdown() {
        clients.values().forEach(group -> group.forEach(Client::stop));
    }
}
