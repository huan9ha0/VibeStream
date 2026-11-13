package com.vibestream.video.playstats;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.CsrfInvalidException;
import com.vibestream.common.exception.GlobalExceptionHandler;
import com.vibestream.common.exception.SecurityExceptionHandler;
import com.vibestream.common.interceptor.SecurityInterceptor;
import com.vibestream.common.security.AnonymousCsrfService;
import com.vibestream.common.security.RequestOriginVerifier;
import com.vibestream.common.security.SessionCsrfService;
import com.vibestream.video.controller.PlayStatsController;
import com.vibestream.video.exception.VideoNotFoundException;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PlayStatsControllerTest {
    private final PlayStatsService stats = mock(PlayStatsService.class);
    private final AnonymousCsrfService anonymous = mock(AnonymousCsrfService.class);
    private final SessionCsrfService sessions = mock(SessionCsrfService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new PlayStatsController(stats, true))
            .addInterceptors(new SecurityInterceptor(anonymous, sessions,
                    new RequestOriginVerifier("http://localhost:8080")))
            .setControllerAdvice(new GlobalExceptionHandler(), new SecurityExceptionHandler()).build();

    @Test
    void guestReceivesStableCookieAndEmptySuccessResponse() throws Exception {
        try (var auth = mockStatic(StpUtil.class)) {
            var result = mvc.perform(post("/api/v1/videos/7/plays").header("Origin", "http://localhost:8080")
                            .header("X-CSRF-Token", "csrf").cookie(new Cookie("vibestream_csrf_context", "context")))
                    .andExpect(status().isNoContent()).andExpect(content().string("")).andReturn();
            String header = result.getResponse().getHeader("Set-Cookie");
            assertNotNull(header);
            assertTrue(header.contains("HttpOnly") && header.contains("Secure") && header.contains("SameSite=Lax"));
            String visitor = header.substring("vibestream_visitor=".length(), header.indexOf(';'));
            verify(stats).report(7, "device:" + visitor);
            verify(anonymous).verify("context", "csrf");
            verifyNoInteractions(sessions);
            mvc.perform(post("/api/v1/videos/7/plays").header("Origin", "http://localhost:8080")
                            .header("X-CSRF-Token", "csrf").cookie(new Cookie("vibestream_csrf_context", "context")))
                    .andExpect(status().isNoContent()).andExpect(header().string("Set-Cookie", header));
            mvc.perform(post("/api/v1/videos/7/plays").header("Origin", "http://localhost:8080")
                            .cookie(new Cookie("vibestream_visitor", visitor)))
                    .andExpect(status().isNoContent()).andExpect(header().doesNotExist("Set-Cookie"));
            verify(stats, times(3)).report(7, "device:" + visitor);
            auth.verify(StpUtil::checkLogin, never());
        }
    }

    @Test
    void signedInViewerComesFromVerifiedSession() throws Exception {
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::getLoginIdDefaultNull).thenReturn("3");
            mvc.perform(post("/api/v1/videos/7/plays").header("Origin", "http://localhost:8080")
                            .header("X-CSRF-Token", "csrf").cookie(new Cookie("vibestream_visitor", "ignored")))
                    .andExpect(status().isNoContent()).andExpect(header().doesNotExist("Set-Cookie"));
            verify(stats).report(7, "user:3");
            verify(sessions).verify("csrf");
            verifyNoInteractions(anonymous);
        }
    }

    @Test
    void crossSiteAndMissingCsrfAreRejectedBeforeCounting() throws Exception {
        try (var auth = mockStatic(StpUtil.class)) {
            mvc.perform(post("/api/v1/videos/7/plays").header("Origin", "https://another.example"))
                    .andExpect(status().isForbidden());
            doThrow(new CsrfInvalidException()).when(anonymous).verify(null, null);
            mvc.perform(post("/api/v1/videos/7/plays").header("Origin", "http://localhost:8080"))
                    .andExpect(status().isForbidden());
            auth.when(StpUtil::getLoginIdDefaultNull).thenReturn("3");
            doThrow(new CsrfInvalidException()).when(sessions).verify(null);
            mvc.perform(post("/api/v1/videos/7/plays").header("Origin", "http://localhost:8080"))
                    .andExpect(status().isForbidden());
            verifyNoInteractions(stats);
        }
    }

    @Test
    void unavailableStorageAndDeletedVideoReturnErrorsWithoutIssuingCookie() throws Exception {
        try (var auth = mockStatic(StpUtil.class)) {
            doThrow(new VideoNotFoundException()).when(stats).report(eq(7L), anyString());
            mvc.perform(post("/api/v1/videos/7/plays").header("Origin", "http://localhost:8080"))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("VIDEO_NOT_FOUND"))
                    .andExpect(header().doesNotExist("Set-Cookie"));
            doThrow(new DataAccessResourceFailureException("redis unavailable")).when(stats).report(eq(8L), anyString());
            mvc.perform(post("/api/v1/videos/8/plays").header("Origin", "http://localhost:8080"))
                    .andExpect(status().isServiceUnavailable()).andExpect(header().doesNotExist("Set-Cookie"));
        }
    }
}
