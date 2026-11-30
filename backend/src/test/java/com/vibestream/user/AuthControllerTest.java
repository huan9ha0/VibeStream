package com.vibestream.user;

import com.vibestream.common.exception.CsrfInvalidException;
import com.vibestream.common.exception.GlobalExceptionHandler;
import com.vibestream.common.exception.SecurityExceptionHandler;
import com.vibestream.user.dto.RegisterRequest;
import com.vibestream.user.dto.RegisterResponse;
import com.vibestream.user.service.LoginService;
import org.mockito.MockedStatic;
import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.user.exception.UserExceptionHandler;
import com.vibestream.user.exception.UsernameTakenException;
import com.vibestream.common.security.AnonymousCsrfService;
import com.vibestream.user.service.RegistrationService;
import com.vibestream.common.security.RequestOriginVerifier;
import com.vibestream.common.security.SessionCsrfService;
import com.vibestream.common.interceptor.SecurityInterceptor;
import com.vibestream.user.controller.AuthController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthControllerTest {

    private static final String VALID_BODY = "{\"username\":\"alice_1\",\"password\":\"password123\",\"nickname\":\"Alice\"}";

    private AnonymousCsrfService csrfService;
    private RegistrationService registrationService;
    private LoginService loginService;
    private MockMvc mockMvc;
    private MockedStatic<StpUtil> stpUtil;

    @BeforeEach
    void setUp() {
        csrfService = mock(AnonymousCsrfService.class);
        registrationService = mock(RegistrationService.class);
        loginService = mock(LoginService.class);
        stpUtil = org.mockito.Mockito.mockStatic(StpUtil.class);
        stpUtil.when(StpUtil::isLogin).thenReturn(false);
        SessionCsrfService sessionCsrfService = mock(SessionCsrfService.class);
        RequestOriginVerifier originVerifier = new RequestOriginVerifier("http://localhost:8080");
        AuthController controller = new AuthController(csrfService, registrationService, loginService, sessionCsrfService, false);
        SecurityInterceptor interceptor = new SecurityInterceptor(csrfService, sessionCsrfService, originVerifier);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addInterceptors(interceptor)
                .setControllerAdvice(new SecurityExceptionHandler(), new UserExceptionHandler(), new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void tearDown() {
        stpUtil.close();
    }

    @Test
    void csrfEndpointSetsHttpOnlyCookieAndReturnsOnlyToken() throws Exception {
        String contextId = token();
        String csrfToken = "B".repeat(43);
        when(csrfService.issue(null)).thenReturn(new AnonymousCsrfService.CsrfContext(contextId, csrfToken));
        mockMvc.perform(get("/api/v1/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.csrfToken").value(csrfToken))
                .andExpect(jsonPath("$.data.contextId").doesNotExist())
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("HttpOnly"),
                        org.hamcrest.Matchers.containsString("SameSite=Lax"),
                        org.hamcrest.Matchers.containsString("Path=/api"),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Domain=")))))
                .andExpect(header().string("Cache-Control", "no-store"));
    }
    @Test
    void rejectsUntrustedOriginBeforeCheckingCsrf() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("Origin", "http://localhost:8080.evil.invalid")
                        .header("Referer", "http://localhost:8080/register")
                        .cookie(new jakarta.servlet.http.Cookie("vibestream_csrf_context", token()))
                        .header("X-CSRF-Token", token())
                        .contentType("application/json")
                        .content(VALID_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        verify(csrfService, never()).verify(any(), any());
        verify(registrationService, never()).register(any());
    }

    @Test
    void invalidOriginDoesNotFallBackToAllowedReferer() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("Origin", "http://attacker.invalid")
                        .header("Referer", "http://localhost:8080/register")
                        .contentType("application/json")
                        .content(VALID_BODY))
                .andExpect(status().isForbidden());
        verify(csrfService, never()).verify(any(), any());
    }

    @Test
    void malformedOriginIsForbiddenAndDoesNotFallBack() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("Origin", "not an origin")
                        .header("Referer", "http://localhost:8080/register")
                        .contentType("application/json")
                        .content(VALID_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        verify(csrfService, never()).verify(any(), any());
    }

    @Test
    void invalidSqlFailureIsNotReportedAsRedisUnavailable() throws Exception {
        when(csrfService.issue(null)).thenThrow(new org.springframework.jdbc.BadSqlGrammarException(
                "query", "invalid sql", new java.sql.SQLException("invalid sql")));
        mockMvc.perform(get("/api/v1/auth/csrf"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }
    @Test
    void missingCsrfValuesAreForbidden() throws Exception {
        doThrow(new CsrfInvalidException()).when(csrfService).verify(null, null);
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("Origin", "http://localhost:8080")
                        .contentType("application/json")
                        .content(VALID_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        verify(registrationService, never()).register(any());
    }

    @Test
    void validRefererCanAuthorizeRequestWhenOriginIsAbsent() throws Exception {
        when(registrationService.register(any(RegisterRequest.class))).thenReturn(new RegisterResponse("42"));
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("Referer", "http://localhost:8080/register")
                        .cookie(new jakarta.servlet.http.Cookie("vibestream_csrf_context", token()))
                        .header("X-CSRF-Token", token())
                        .contentType("application/json")
                        .content(VALID_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.userId").value("42"))
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(csrfService).verify(eq(token()), eq(token()));
    }

    @Test
    void malformedJsonReturnsSafeBadRequest() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("Origin", "http://localhost:8080")
                        .cookie(new jakarta.servlet.http.Cookie("vibestream_csrf_context", token()))
                        .header("X-CSRF-Token", token())
                        .contentType("application/json")
                        .content("{\"password\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"))
                .andExpect(jsonPath("$.message").value("请求格式不正确"));
        verify(registrationService, never()).register(any());
    }
    @Test
    void rejectsUnknownFieldsAndMapsDuplicateUsername() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("Origin", "http://localhost:8080")
                        .cookie(new jakarta.servlet.http.Cookie("vibestream_csrf_context", token()))
                        .header("X-CSRF-Token", token())
                        .contentType("application/json")
                        .content(VALID_BODY.substring(0, VALID_BODY.length() - 1) + ",\"status\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
        verify(registrationService, never()).register(any());

        when(registrationService.register(any(RegisterRequest.class))).thenThrow(new UsernameTakenException(null));
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("Origin", "http://localhost:8080")
                        .cookie(new jakarta.servlet.http.Cookie("vibestream_csrf_context", token()))
                        .header("X-CSRF-Token", token())
                        .contentType("application/json")
                        .content(VALID_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USERNAME_TAKEN"));
    }

    @Test
    void redisFailureDoesNotReturnCsrfCookie() throws Exception {
        when(csrfService.issue(null)).thenThrow(new DataAccessResourceFailureException("redis unavailable"));
        mockMvc.perform(get("/api/v1/auth/csrf"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "[]",
            "null",
            "{\"username\":\"alice_1\",\"password\":\"password123\"}",
            "{\"username\":12345,\"password\":\"password123\",\"nickname\":\"Alice\"}",
            "{\"username\":\"alice_1\",\"password\":12345678,\"nickname\":\"Alice\"}",
            "{\"username\":\"alice_1\",\"password\":\"password123\",\"nickname\":true}",
            "{\"username\":\"alice_1\",\"password\":\" \" ,\"nickname\":\"Alice\"}"
    })
    void invalidRegisterBodyNeverReachesService(String body) throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("Origin", "http://localhost:8080")
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
        verify(registrationService, never()).register(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "[]", "null",
            "{\"username\":\"alice_1\"}",
            "{\"username\":\"alice_1\",\"password\":null}",
            "{\"username\":\"alice_1\",\"password\":\" \"}",
            "{\"username\":12345,\"password\":\"password123\"}",
            "{\"username\":\"alice_1\",\"password\":12345678}",
            "{\"username\":\"alice_1\",\"password\":\"password123\",\"status\":0}"
    })
    void invalidLoginBodyNeverReachesService(String body) throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .header("Origin", "http://localhost:8080")
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
        verify(loginService, never()).login(any());
    }

    @Test
    void validLoginBodyBindsToRequestDto() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .header("Origin", "http://localhost:8080")
                        .contentType("application/json")
                        .content("{\"username\":\"alice_1\",\"password\":\"password123\"}"))
                .andExpect(status().isOk());
        verify(loginService).login(org.mockito.ArgumentMatchers.argThat(request ->
                request.getUsername().equals("alice_1") && request.getPassword().equals("password123")));
    }

    private String token() {
        return "A".repeat(43);
    }
}