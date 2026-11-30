package com.vibestream.user.controller;

import com.vibestream.common.ApiResponse;
import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.user.dto.CsrfResponse;
import com.vibestream.user.dto.LoginRequest;
import com.vibestream.user.dto.LoginResponse;
import com.vibestream.user.dto.RegisterRequest;
import com.vibestream.user.dto.RegisterResponse;
import com.vibestream.common.security.AnonymousCsrfService;
import com.vibestream.common.security.SessionCsrfService;
import com.vibestream.user.service.LoginService;
import com.vibestream.user.service.RegistrationService;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private static final String CSRF_COOKIE = "vibestream_csrf_context";

    private final AnonymousCsrfService anonymousCsrfService;
    private final RegistrationService registrationService;
    private final LoginService loginService;
    private final SessionCsrfService sessionCsrfService;
    private final boolean cookieSecure;

    public AuthController(
            AnonymousCsrfService anonymousCsrfService,
            RegistrationService registrationService,
            LoginService loginService,
            SessionCsrfService sessionCsrfService,
            @Value("${app.security.cookie-secure:false}") boolean cookieSecure) {
        this.anonymousCsrfService = anonymousCsrfService;
        this.registrationService = registrationService;
        this.loginService = loginService;
        this.sessionCsrfService = sessionCsrfService;
        this.cookieSecure = cookieSecure;
    }

    @GetMapping("/csrf")
    public ResponseEntity<ApiResponse<CsrfResponse>> issueCsrf(
            @CookieValue(name = CSRF_COOKIE, required = false) String contextId,
            HttpServletRequest request,
            HttpServletResponse response) {
        String requestId = ensureRequestId(request);
        if (StpUtil.isLogin()) {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(new ApiResponse<>("OK", "成功", new CsrfResponse(sessionCsrfService.currentToken()), requestId));
        }

        AnonymousCsrfService.CsrfContext csrfContext = anonymousCsrfService.issue(contextId);

        if (!csrfContext.contextId().equals(contextId)) {
            ResponseCookie cookie = ResponseCookie.from(CSRF_COOKIE, csrfContext.contextId())
                    .httpOnly(true)
                    .secure(cookieSecure)
                    .sameSite("Lax")
                    .path("/api")
                    .maxAge(AnonymousCsrfService.TTL)
                    .build();
            response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        }

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "成功", new CsrfResponse(csrfContext.csrfToken()), requestId));
    }

    @PostMapping(value = "/register", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<RegisterResponse>> register(
            @Valid @RequestBody RegisterRequest registerRequest,
            HttpServletRequest request) {
        RegisterResponse result = registrationService.register(registerRequest);
        String requestId = ensureRequestId(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "注册成功", result, requestId));
    }

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<LoginResponse>> login(
            @Valid @RequestBody LoginRequest loginRequest,
            HttpServletRequest request) {
        String requestId = ensureRequestId(request);
        LoginResponse result = loginService.login(loginRequest);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "登录成功", result, requestId));
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            HttpServletRequest request,
            HttpServletResponse response) {
        String requestId = ensureRequestId(request);
        String token = StpUtil.getTokenValue();

        // 只撤销当前 Token，不影响同一账号的其他设备。
        if (token != null && !token.isBlank()) {
            StpUtil.logoutByTokenValue(token);
        }

        // 服务端撤销完成后，再通知浏览器清除登录 Cookie。
        ResponseCookie cookie = ResponseCookie.from("vibestream_session", "")
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Lax")
                .path("/api")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "退出成功", null, requestId));
    }

    private String ensureRequestId(HttpServletRequest request) {
        String requestId = (String) request.getAttribute("requestId");
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
            request.setAttribute("requestId", requestId);
        }
        return requestId;
    }
}