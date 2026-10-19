package com.vibestream.user.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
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

import java.util.Iterator;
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
            @RequestBody JsonNode body,
            HttpServletRequest request) {
        ensureRequestId(request);
        RegisterRequest registerRequest = parseRegisterRequest(body);
        RegisterResponse result = registrationService.register(registerRequest);
        String requestId = ensureRequestId(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "注册成功", result, requestId));
    }

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<LoginResponse>> login(
            @RequestBody JsonNode body,
            HttpServletRequest request) {
        String requestId = ensureRequestId(request);
        if (body == null || !body.isObject() || body.size() != 2) {
            throw new InvalidArgumentException("请求格式不正确");
        }
        LoginRequest loginRequest = new LoginRequest();
        loginRequest.setUsername(requiredText(body, "username"));
        loginRequest.setPassword(requiredText(body, "password"));
        LoginResponse result = loginService.login(loginRequest);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "登录成功", result, requestId));
    }

    private RegisterRequest parseRegisterRequest(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new InvalidArgumentException("请求格式不正确");
        }
        Iterator<String> names = body.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (!name.equals("username") && !name.equals("password") && !name.equals("nickname")) {
                throw new InvalidArgumentException("请求包含不支持的字段");
            }
        }

        RegisterRequest request = new RegisterRequest();
        request.setUsername(requiredText(body, "username"));
        request.setPassword(requiredText(body, "password"));
        request.setNickname(requiredText(body, "nickname"));
        return request;
    }

    private String requiredText(JsonNode body, String name) {
        JsonNode value = body.get(name);
        if (value == null || !value.isTextual()) {
            throw new InvalidArgumentException("请求字段格式不正确");
        }
        return value.textValue();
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