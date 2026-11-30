package com.vibestream.comment.service;

import com.vibestream.comment.cache.HotCommentCacheEntry;
import com.vibestream.comment.cache.HotCommentCacheService;
import com.vibestream.comment.dto.CommentPage;
import com.vibestream.comment.mapper.CommentListMapper;
import com.vibestream.comment.mapper.ReplyMapper;
import com.vibestream.common.exception.InvalidArgumentException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CommentListServiceTest {
    private final LocalDateTime time = LocalDateTime.of(2026, 11, 8, 1, 0);
    private CommentListMapper comments;
    private CommentAuthors authors;
    private HotCommentCacheService cache;
    private PlatformTransactionManager transactions;
    private SimpleTransactionStatus status;
    private CommentListService service;

    @BeforeEach
    void setUp() {
        comments = mock(CommentListMapper.class);
        authors = mock(CommentAuthors.class);
        cache = mock(HotCommentCacheService.class);
        transactions = mock(PlatformTransactionManager.class);
        status = new SimpleTransactionStatus();
        when(transactions.getTransaction(any())).thenReturn(status);
        service = new CommentListService(comments, authors, mock(ReplyMapper.class), cache, transactions);
    }

    private List<CommentListMapper.Row> rows(int count) {
        return IntStream.range(0, count).mapToObj(i -> new CommentListMapper.Row(
                100L - i, "正文", time.minusSeconds(i), 3, "作者", "bucket", "avatar", 100 - i, 0)).toList();
    }

    @Test
    void hotFirstPageUsesCacheWithoutDatabaseAndCursorUsesTwentiethRow() {
        var rows = rows(21);
        when(cache.get(1)).thenReturn(new HotCommentCacheEntry(true, rows));
        when(authors.view(3, "作者", "bucket", "avatar"))
                .thenReturn(new CommentPage.Author("3", "作者", "fresh-signed-url"));
        var result = service.list(1, "hot", null, false);
        assertEquals(20, result.items().size());
        assertNull(result.commentCount());
        assertEquals("fresh-signed-url", result.items().getFirst().author().avatarUrl());
        var cursor = CommentCursor.decode(result.nextCursor(), 1, "hot");
        assertEquals(rows.get(19).id(), cursor.id());
        assertEquals(rows.get(19).likeCount(), cursor.likes());
        assertEquals(rows.get(19).createdAt(), cursor.time());
        verifyNoInteractions(comments, transactions);
        verify(authors, times(20)).view(3, "作者", "bucket", "avatar");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 20})
    void cachedLastPageHasNoNextCursor(int count) {
        when(cache.get(1)).thenReturn(new HotCommentCacheEntry(true, rows(count)));
        var result = service.list(1, "hot", null, false);
        assertEquals(count, result.items().size());
        assertNull(result.nextCursor());
        verifyNoInteractions(comments, transactions);
    }

    @Test
    void manualRefreshOnlyQueriesLatestTotal() {
        when(cache.get(1)).thenReturn(new HotCommentCacheEntry(true, List.of()));
        when(comments.publishedVideoCount(1)).thenReturn(37L);
        assertEquals(37L, service.list(1, "hot", null, true).commentCount());
        verify(comments).publishedVideoCount(1);
        verifyNoMoreInteractions(comments);
        verifyNoInteractions(transactions);
    }

    @Test
    void cachedNotFoundReturns404WithoutAnotherQuery() {
        when(cache.get(1)).thenReturn(new HotCommentCacheEntry(false, List.of()));
        assertEquals(404, assertThrows(CommentException.class,
                () -> service.list(1, "hot", null, true)).status().value());
        verifyNoInteractions(comments, transactions);
    }

    @ParameterizedTest
    @ValueSource(strings = {"latest", "hot"})
    void uncachedPagesQueryInsideReadOnlyTransaction(String sort) {
        var cursor = "hot".equals(sort) ? new CommentCursor(12, time, 30) : null;
        String token = cursor == null ? null : cursor.encode(1, sort);
        when(comments.publishedVideoCount(1)).thenReturn(9L);
        when(comments.list(eq(1L), eq("hot".equals(sort)), any(), any(), any(), eq(21)))
                .thenReturn(List.of());
        var result = service.list(1, sort, token, cursor == null);
        if (cursor == null) assertEquals(9L, result.commentCount());
        else assertNull(result.commentCount());
        verifyNoInteractions(cache);
        verify(transactions).getTransaction(argThat(definition -> definition.isReadOnly()
                && definition.getIsolationLevel() == TransactionDefinition.ISOLATION_REPEATABLE_READ));
        verify(transactions).commit(status);
        verify(comments).list(1, "hot".equals(sort), cursor == null ? null : cursor.likes(),
                cursor == null ? null : cursor.time(), cursor == null ? null : cursor.id(), 21);
    }

    @Test
    void databaseFailureRollsBackAndDoesNotFallbackToCache() {
        var error = new QueryTimeoutException("database timeout");
        when(comments.publishedVideoCount(1)).thenThrow(error);
        assertSame(error, assertThrows(QueryTimeoutException.class,
                () -> service.list(1, "latest", null, false)));
        verify(transactions).rollback(status);
        verifyNoInteractions(cache);
    }

    @Test
    void invalidInputsAreRejectedBeforeCacheOrDatabase() {
        assertThrows(InvalidArgumentException.class, () -> service.list(0, "hot", null, false));
        assertThrows(CommentException.class, () -> service.list(1, "hot", "bad-cursor", false));
        String token = new CommentCursor(12, time, 30).encode(1, "hot");
        assertThrows(InvalidArgumentException.class, () -> service.list(1, "hot", token, true));
        verifyNoInteractions(cache, comments, transactions);
    }
}
