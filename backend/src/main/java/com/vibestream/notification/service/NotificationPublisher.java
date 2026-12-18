package com.vibestream.notification.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

@Component
@RequiredArgsConstructor
@Slf4j
public class NotificationPublisher {
    static final String CHANNEL = "vibestream:notification:v1";
    private record Event(int version, String userId, String seq, boolean opened, String message) {}

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final AtomicLong dropped = new AtomicLong();
    // 提交回调不能等待 Redis，也不能在队列满时回到业务线程执行。
    private final ThreadPoolExecutor sender = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1024), Thread.ofPlatform().daemon().name("notification-publisher").factory());

    @TransactionalEventListener
    public void afterCommit(NotificationChange change) {
        try {
            sender.execute(() -> publish(change));
        } catch (RejectedExecutionException full) {
            recordDrop(full);
        }
    }

    private void publish(NotificationChange change) {
        var event = new Event(1, Long.toString(change.userId()), Long.toString(change.seq()),
                change.opened(), change.message());
        try {
            redis.convertAndSend(CHANNEL, json.writeValueAsString(event));
        } catch (RuntimeException | JsonProcessingException failure) {
            recordDrop(failure);
        }
    }

    private void recordDrop(Exception failure) {
        long count = dropped.incrementAndGet();
        if (count == 1 || count % 100 == 0) {
            log.warn("实时通知发布失败，累计丢弃 {} 条，原因 {}", count, failure.getClass().getSimpleName());
        }
    }

    @PreDestroy
    public void close() {
        sender.shutdown();
        try {
            if (!sender.awaitTermination(3, TimeUnit.SECONDS)) sender.shutdownNow();
        } catch (InterruptedException interrupted) {
            sender.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
