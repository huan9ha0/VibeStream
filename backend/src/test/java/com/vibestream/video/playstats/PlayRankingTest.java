package com.vibestream.video.playstats;

import cn.dev33.satoken.stp.StpUtil;
import com.github.benmanes.caffeine.cache.LoadingCache;
import com.vibestream.common.exception.GlobalExceptionHandler;
import com.vibestream.common.interceptor.SecurityInterceptor;
import com.vibestream.common.security.AnonymousCsrfService;
import com.vibestream.common.security.RequestOriginVerifier;
import com.vibestream.common.security.SessionCsrfService;
import com.vibestream.media.service.MediaUrlService;
import com.vibestream.video.controller.PlayRankingController;
import com.vibestream.video.mapper.CreatorWorksMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PlayRankingTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final CreatorWorksMapper cards = mock(CreatorWorksMapper.class);
    private final MediaUrlService media = mock(MediaUrlService.class);
    private final PlayRanking ranking = new PlayRanking(redis, cards, media);
    private final LocalDate today = LocalDate.now(PlayStatsService.BEIJING);

    @AfterEach
    void stop() { ranking.stop(); }

    @SuppressWarnings("unchecked")
    private void result(List<String> values) {
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenReturn(values);
    }

    @SuppressWarnings("unchecked")
    private LoadingCache<PlayRanking.Key, PlayRanking.Board> cache() {
        return (LoadingCache<PlayRanking.Key, PlayRanking.Board>) ReflectionTestUtils.getField(ranking, "cache");
    }

    @Test
    void preservesRankOrderFiltersInvisibleVideosAndCachesCards() {
        result(List.of(today.toString(), "9", "100", "8", "80", "7", "50"));
        when(cards.rankedCards(List.of(9L, 8L, 7L))).thenReturn(List.of(
                new CreatorWorksMapper.RankedCard(7, "七", 2, "作者", null, null),
                new CreatorWorksMapper.RankedCard(9, "九", 2, "作者", null, null)));
        var board = ranking.board("day");
        assertEquals(List.of("9", "7"), board.items().stream().map(PlayRanking.Item::id).toList());
        assertEquals(List.of(1, 2), board.items().stream().map(PlayRanking.Item::rank).toList());
        assertEquals(List.of(100L, 50L), board.items().stream().map(PlayRanking.Item::pv).toList());
        assertTrue(board.items().stream().allMatch(item -> item.coverUrl() == null));
        assertSame(board, ranking.board("day"));
        verify(cards, times(1)).rankedCards(anyList());
        verifyNoInteractions(media);
    }

    @Test
    void failedRefreshKeepsPreviousWeekAndSuccessfulRefreshSwitchesDate() {
        result(List.of(today.minusDays(1).toString()));
        var previous = ranking.board("week");
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenThrow(new DataAccessResourceFailureException("redis down"));
        assertThrows(CompletionException.class, () -> cache().refresh(new PlayRanking.Key("week", null)).join());
        assertSame(previous, ranking.board("week"));
        // doReturn 避免重新设置 stub 时调用上一段故障行为。
        doReturn(List.of(today.toString())).when(redis)
                .execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString());
        // 失败 future 完成后，Caffeine 还会异步移除进行中标记。
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(2))
                .ignoreException(CompletionException.class)
                .untilAsserted(() -> assertEquals(today, cache().refresh(new PlayRanking.Key("week", null)).join().date()));
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(2))
                .untilAsserted(() -> assertEquals(today, ranking.board("week").date()));
    }

    @Test
    void yesterdayDayCacheCannotBecomeTodaysBoard() {
        result(List.of(today.minusDays(1).toString()));
        cache().get(new PlayRanking.Key("day", today.minusDays(1)));
        result(List.of(today.toString()));
        assertEquals(today, ranking.board("day").date());
        verifyNoInteractions(cards);
    }

    @Test
    void missingWeekIsUnavailableWhileEmptyDayIsValid() {
        result(List.of());
        assertThrows(DataAccessResourceFailureException.class, () -> ranking.board("week"));
        result(List.of(today.toString()));
        assertTrue(ranking.board("day").items().isEmpty());
        verifyNoInteractions(cards);
    }

    @Test
    void endpointAllowsGuestsAndRejectsUnsupportedQueryParameters() throws Exception {
        result(List.of(today.toString()));
        var security = new SecurityInterceptor(mock(AnonymousCsrfService.class), mock(SessionCsrfService.class),
                mock(RequestOriginVerifier.class));
        var mvc = MockMvcBuilders.standaloneSetup(new PlayRankingController(ranking)).addInterceptors(security)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        try (var auth = mockStatic(StpUtil.class)) {
            mvc.perform(get("/api/v1/videos/ranking"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
            auth.verify(StpUtil::checkLogin, never());
        }
        mvc.perform(get("/api/v1/videos/ranking?period=monthly")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/videos/ranking?period=day&period=week")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/videos/ranking?period=")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/videos/ranking?limit=1000")).andExpect(status().isBadRequest());
    }
}
