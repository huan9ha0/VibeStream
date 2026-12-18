package com.vibestream.notification.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

// Run only against disposable services. The Redis channel must have no other publishers.
class NotificationPublishIT {
    private final ObjectMapper json = new ObjectMapper();

    @Test void twoInstancesPublishAfterCommitAndSkipRollback() throws Exception {
        var messages = new LinkedBlockingQueue<byte[]>();
        try (var first = instance(); var second = instance()) {
            var listener = new RedisMessageListenerContainer();
            listener.setConnectionFactory(first.getBean(LettuceConnectionFactory.class));
            listener.addMessageListener((message, pattern) -> messages.add(message.getBody()),
                    new ChannelTopic("vibestream:notification:v1"));
            listener.afterPropertiesSet();
            try {
                listener.start();
                assertTrue(listener.isListening());
                // The next committed event on the same FIFO sender is the rollback barrier.
                transact(first, 10, true);
                transact(first, 11, false);
                assertEvent(messages, 11);
                transact(second, 12, false);
                assertEvent(messages, 12);
            } finally {
                listener.destroy();
            }
        }
    }

    @Test void redisFailureDoesNotChangeTransactionOutcome() {
        try (var app = instance()) {
            var redis = app.getBean(StringRedisTemplate.class);
            doThrow(new IllegalStateException("offline")).when(redis).convertAndSend(anyString(), anyString());
            transact(app, 13, false);
            verify(redis, timeout(3000)).convertAndSend(anyString(), anyString());
            assertEquals(1, app.getBean(JdbcTemplate.class).queryForObject(
                    "SELECT COUNT(*) FROM committed WHERE seq = 13", Integer.class));
        }
    }

    private void assertEvent(LinkedBlockingQueue<byte[]> messages, long seq) throws Exception {
        var payload = messages.poll(5, TimeUnit.SECONDS);
        assertNotNull(payload);
        var expected = json.createObjectNode().put("version", 1).put("userId", "7")
                .put("seq", Long.toString(seq)).put("opened", false).put("message", "published");
        assertEquals(expected, json.readTree(payload));
    }

    private void transact(AnnotationConfigApplicationContext app, long seq, boolean rollback) {
        var tx = new TransactionTemplate(app.getBean(DataSourceTransactionManager.class));
        tx.executeWithoutResult(status -> {
            app.getBean(JdbcTemplate.class).update("INSERT INTO committed VALUES (?)", seq);
            app.publishEvent(new NotificationChange(7, seq, false, "published"));
            if (rollback) status.setRollbackOnly();
        });
    }

    private AnnotationConfigApplicationContext instance() {
        var app = new AnnotationConfigApplicationContext();
        app.registerBean(TransactionalEventListenerFactory.class);
        app.registerBean(LettuceConnectionFactory.class, () -> new LettuceConnectionFactory(
                required("REDIS_HOST"), Integer.parseInt(required("REDIS_PORT"))));
        app.registerBean(StringRedisTemplate.class,
                () -> spy(new StringRedisTemplate(app.getBean(LettuceConnectionFactory.class))));
        app.registerBean(ObjectMapper.class, () -> json);
        app.register(NotificationPublisher.class);
        // One private connection per context keeps the temporary table local to that session.
        var db = new SingleConnectionDataSource(
                required("MYSQL_URL"), required("MYSQL_USER"), required("MYSQL_PASSWORD"), true);
        app.registerBean("db", SingleConnectionDataSource.class, () -> db);
        app.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(db));
        app.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(db));
        app.refresh();
        app.getBean(JdbcTemplate.class).execute("CREATE TEMPORARY TABLE committed (seq BIGINT PRIMARY KEY) ENGINE=InnoDB");
        return app;
    }

    private String required(String suffix) {
        return java.util.Objects.requireNonNull(System.getenv("VIBESTREAM_TEST_" + suffix), suffix);
    }
}
