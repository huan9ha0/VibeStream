package com.vibestream.common.interceptor;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.CsrfInvalidException;
import com.vibestream.common.exception.GlobalExceptionHandler;
import com.vibestream.common.exception.SecurityExceptionHandler;
import com.vibestream.common.security.AnonymousCsrfService;
import com.vibestream.common.security.RequestOriginVerifier;
import com.vibestream.common.security.SessionCsrfService;
import com.vibestream.user.exception.UserExceptionHandler;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.mockito.MockedStatic;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SecurityInterceptorTest {

    private static final String TOKEN = "A".repeat(43);
    private AnonymousCsrfService anonymousCsrfService;
    private SessionCsrfService sessionCsrfService;
    private RequestOriginVerifier originVerifier;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        anonymousCsrfService = mock(AnonymousCsrfService.class);
        sessionCsrfService = mock(SessionCsrfService.class);
        originVerifier = mock(RequestOriginVerifier.class);
        SecurityInterceptor interceptor = new SecurityInterceptor(
                anonymousCsrfService, sessionCsrfService, originVerifier);
        mockMvc = MockMvcBuilders.standaloneSetup(new TestController())
                .addInterceptors(interceptor)
                .setControllerAdvice(new SecurityExceptionHandler(), new UserExceptionHandler(), new GlobalExceptionHandler())
                .build();
    }

    @Test
    void publicReadSkipsAuthenticationAndCsrf() throws Exception {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            mockMvc.perform(get("/api/v1/videos/feed")).andExpect(status().isOk());
            stp.verify(StpUtil::checkLogin, never());
        }
        verify(anonymousCsrfService, never()).verify(any(), any());
        verify(sessionCsrfService, never()).verify(any());
        verify(originVerifier, never()).verify(any());
    }

    @Test
    void anonymousRegisterAndLoginUseAnonymousCsrfOnly() throws Exception {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            mockMvc.perform(post("/api/v1/auth/register").header("Origin", "http://localhost:8080")
                            .cookie(new Cookie("vibestream_csrf_context", TOKEN)).header("X-CSRF-Token", TOKEN))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/auth/login").header("Origin", "http://localhost:8080")
                            .cookie(new Cookie("vibestream_csrf_context", TOKEN)).header("X-CSRF-Token", TOKEN))
                    .andExpect(status().isOk());
            stp.verify(StpUtil::checkLogin, never());
        }
        verify(anonymousCsrfService, org.mockito.Mockito.times(2)).verify(eq(TOKEN), eq(TOKEN));
        verify(sessionCsrfService, never()).verify(any());
    }

    @Test
    void protectedReadAndUnlistedControllerRequireLogin() throws Exception {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::checkLogin).thenThrow(notLoggedIn());
            mockMvc.perform(get("/api/v1/protected"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("LOGIN_REQUIRED"));
            mockMvc.perform(get("/api/v1/new-controller"))
                    .andExpect(status().isUnauthorized());
            stp.verify(StpUtil::checkLogin, org.mockito.Mockito.times(2));
        }
        verify(sessionCsrfService, never()).verify(any());
    }

    @Test
    void loginCheckRunsBeforeCsrfAndPostCannotUsePublicGetWhitelist() throws Exception {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::checkLogin).thenThrow(notLoggedIn());
            mockMvc.perform(post("/api/v1/protected").header("Origin", "http://localhost:8080"))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(post("/api/v1/videos/feed").header("Origin", "http://localhost:8080"))
                    .andExpect(status().isUnauthorized());
        }
        verify(originVerifier, never()).verify(any());
        verify(sessionCsrfService, never()).verify(any());
    }

    @Test
    void authenticatedWriteRequiresValidSessionCsrf() throws Exception {
        doThrow(new CsrfInvalidException()).when(sessionCsrfService).verify(null);
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            mockMvc.perform(post("/api/v1/protected").header("Origin", "http://localhost:8080"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
            stp.verify(StpUtil::checkLogin);
        }
        verify(originVerifier).verify(any());
        verify(sessionCsrfService).verify(null);

        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            mockMvc.perform(post("/api/v1/protected").header("Origin", "http://localhost:8080")
                            .header("X-CSRF-Token", TOKEN))
                    .andExpect(status().isOk());
        }
        verify(sessionCsrfService).verify(TOKEN);
    }

    @Test
    void tokenTimeoutUsesSessionExpiredAndRedisFailureStays503() throws Exception {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::checkLogin).thenThrow(new NotLoginException(
                    "session timed out", "login", NotLoginException.TOKEN_TIMEOUT));
            mockMvc.perform(get("/api/v1/protected"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"))
                    .andExpect(jsonPath("$.message").value("登录已过期，请重新登录"));
        }

        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::checkLogin).thenThrow(
                    new org.springframework.data.redis.RedisConnectionFailureException("redis unavailable"));
            mockMvc.perform(get("/api/v1/protected"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
        }
        doThrow(new DataAccessResourceFailureException("redis unavailable"))
                .when(anonymousCsrfService).verify(eq(TOKEN), eq(TOKEN));
        mockMvc.perform(post("/api/v1/auth/register").header("Origin", "http://localhost:8080")
                        .cookie(new Cookie("vibestream_csrf_context", TOKEN)).header("X-CSRF-Token", TOKEN))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }

    private NotLoginException notLoggedIn() {
        return new NotLoginException("not logged in", "login", NotLoginException.NOT_TOKEN);
    }

    @RestController
    @RequestMapping("/api/v1")
    static class TestController {
        @RequestMapping(value = "/videos/feed", method = {RequestMethod.GET, RequestMethod.POST})
        String feed() { return "feed"; }
        @GetMapping("/auth/csrf")
        String csrf() { return "csrf"; }
        @PostMapping("/auth/register")
        String register() { return "register"; }
        @PostMapping("/auth/login")
        String login() { return "login"; }
        @GetMapping("/protected")
        String protectedRead() { return "protected"; }
        @PostMapping("/protected")
        String protectedWrite() { return "written"; }
        @GetMapping("/new-controller")
        String unlisted() { return "new"; }
    }
}