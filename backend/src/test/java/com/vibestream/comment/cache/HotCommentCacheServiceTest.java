package com.vibestream.comment.cache;

import com.vibestream.comment.service.CommentException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisTimeoutException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Timeout(10)
class HotCommentCacheServiceTest {
    private final HotCommentCacheEntry page = new HotCommentCacheEntry(true, List.of());
    private HotCommentCacheStore store;
    private HotCommentLoader loader;
    private RedissonClient redisson;
    private RLock lock;
    private HotCommentCacheProperties properties;
    private HotCommentCacheService service;

    @BeforeEach
    void setUp() throws Exception {
        store = mock(HotCommentCacheStore.class);
        loader = mock(HotCommentLoader.class);
        redisson = mock(RedissonClient.class);
        lock = mock(RLock.class);
        properties = new HotCommentCacheProperties();
        when(redisson.getLock(anyString())).thenReturn(lock);
        when(lock.tryLock(300, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(store.beginRebuild(anyLong())).thenReturn("token");
        when(store.putIfCurrent(anyLong(), anyString(), any())).thenReturn(true);
        when(loader.load(anyLong())).thenReturn(page);
        service = new HotCommentCacheService(store, loader, redisson, properties);
    }

    @Test
    void cacheHitDoesNotLoadOrLock() {
        when(store.get(1)).thenReturn(page);
        assertSame(page, service.get(1));
        verifyNoInteractions(loader, redisson);
    }

    @ParameterizedTest
    @ValueSource(strings = {"read", "lock", "recheck", "token"})
    void redisFailureBeforeLoadFallsBackOnceAndStartsCooldown(String stage) throws Exception {
        var unavailable = new RedisConnectionFailureException("offline");
        switch (stage) {
            case "read" -> when(store.get(1)).thenThrow(unavailable);
            case "lock" -> when(lock.tryLock(300, TimeUnit.MILLISECONDS))
                    .thenThrow(new RedisTimeoutException("offline"));
            case "recheck" -> when(store.get(1)).thenReturn(null).thenThrow(unavailable);
            case "token" -> when(store.beginRebuild(1)).thenThrow(unavailable);
        }
        assertSame(page, service.get(1));
        assertSame(page, service.get(2));
        verify(loader).load(1);
        verify(loader).load(2);
        verify(store, never()).get(2);
        verify(store, never()).putIfCurrent(anyLong(), anyString(), any());
    }

    @Test
    void writeFailureReturnsLoadedDataWithoutSecondQuery() {
        when(store.putIfCurrent(eq(1L), anyString(), any()))
                .thenThrow(new QueryTimeoutException("Redis timeout"));
        assertSame(page, service.get(1));
        verify(loader, times(1)).load(1);
        verify(lock).unlock();
        assertSame(page, service.get(2));
        verify(store, never()).get(2);
    }

    @Test
    void databaseTimeoutDoesNotRetryOrOpenRedisCircuit() {
        var failure = new QueryTimeoutException("MySQL timeout");
        when(loader.load(1)).thenThrow(failure);
        assertSame(failure, assertThrows(QueryTimeoutException.class, () -> service.get(1)));
        verify(loader, times(1)).load(1);
        verify(store, never()).putIfCurrent(anyLong(), anyString(), any());
        when(store.get(2)).thenReturn(page);
        assertSame(page, service.get(2));
        verify(store).get(2);
    }

    @Test
    void corruptCacheAndRejectedPublicationDoNotTriggerFallback() {
        var corrupt = new IllegalStateException("invalid JSON");
        when(store.get(1)).thenThrow(corrupt);
        assertSame(corrupt, assertThrows(IllegalStateException.class, () -> service.get(1)));
        verifyNoInteractions(loader);
        when(store.putIfCurrent(eq(2L), anyString(), any())).thenReturn(false);
        assertEquals(503, assertThrows(CommentException.class, () -> service.get(2)).status().value());
        verify(loader, times(1)).load(2);
    }

    @Test
    void unlockFailureDoesNotReplaceDatabaseFailure() {
        var databaseFailure = new QueryTimeoutException("MySQL timeout");
        when(loader.load(1)).thenThrow(databaseFailure);
        doThrow(new RedisTimeoutException("offline")).when(lock).unlock();
        assertSame(databaseFailure, assertThrows(QueryTimeoutException.class, () -> service.get(1)));
        verify(loader, times(1)).load(1);
        assertSame(page, service.get(2));
        verify(store, never()).get(2);
    }

    @Test
    void fallbackSharesLoadBoundsWaitAndReleasesPermitAfterFailure() throws Exception {
        properties.setMaxConcurrentLoads(1);
        properties.setFallbackWaitMillis(10);
        service = new HotCommentCacheService(store, loader, redisson, properties);
        when(store.get(0)).thenThrow(new RedisConnectionFailureException("offline"));
        service.get(0); // 打开冷却期。
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var databaseFailure = new QueryTimeoutException("MySQL timeout");
        when(loader.load(1)).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            throw databaseFailure;
        });
        var executor = Executors.newSingleThreadExecutor();
        try {
            var owner = executor.submit(() -> service.get(1));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertEquals(503, assertThrows(CommentException.class, () -> service.get(1)).status().value());
            assertEquals(503, assertThrows(CommentException.class, () -> service.get(2)).status().value());
            verify(loader, times(1)).load(1);
            verify(loader, never()).load(2);
            release.countDown();
            assertSame(databaseFailure, assertThrows(ExecutionException.class,
                    () -> owner.get(2, TimeUnit.SECONDS)).getCause());
            // 许可和失败的共享结果都已清理，下一请求可以重新查询。
            doReturn(page).when(loader).load(1);
            assertSame(page, service.get(1));
            assertSame(page, service.get(2));
            verify(loader, times(2)).load(1);
            verify(loader).load(2);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void interruptedWaitPreservesInterruptAndDoesNotLoadAgain() throws Exception {
        when(lock.tryLock(300, TimeUnit.MILLISECONDS)).thenThrow(new InterruptedException());
        try {
            assertThrows(CommentException.class, () -> service.get(1));
            assertTrue(Thread.currentThread().isInterrupted());
            verifyNoInteractions(loader);
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rateLimitRejectsBeforeRedisAndDatabaseEvenDuringCooldown(boolean redisDown) {
        properties.setRequestsPerSecond(1);
        service = new HotCommentCacheService(store, loader, redisson, properties);
        if (redisDown) {
            when(store.get(1)).thenThrow(new RedisConnectionFailureException("offline"));
        } else {
            when(store.get(1)).thenReturn(page);
        }
        assertSame(page, service.get(1));
        var rejected = assertThrows(CommentException.class, () -> service.get(2));
        assertEquals(429, rejected.status().value());
        assertEquals("TOO_MANY_REQUESTS", rejected.code());
        verify(store, never()).get(2);
        verify(loader, never()).load(2);
    }
}
