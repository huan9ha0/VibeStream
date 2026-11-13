package com.vibestream.common.interceptor;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.security.AnonymousCsrfService;
import com.vibestream.common.security.RequestOriginVerifier;
import com.vibestream.common.security.SessionCsrfService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.UUID;

@Component
@RequiredArgsConstructor
public class SecurityInterceptor implements HandlerInterceptor {

    public static final String PLAY_USER_ID = SecurityInterceptor.class.getName() + ".PLAY_USER_ID";

    private static final String CONTEXT_COOKIE = "vibestream_csrf_context";
    private static final String CSRF_HEADER = "X-CSRF-Token";

    private final AnonymousCsrfService anonymousCsrfService;
    private final SessionCsrfService sessionCsrfService;
    private final RequestOriginVerifier requestOriginVerifier;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        ensureRequestId(request);

        String method = request.getMethod();
        String path = getMatchedPath(request);
        if (isPublicRead(method, path)) {
            return true;
        }
        if (isAnonymousWrite(method, path)) {
            requestOriginVerifier.verify(request);
            anonymousCsrfService.verify(readCookie(request, CONTEXT_COOKIE), request.getHeader(CSRF_HEADER));
            return true;
        }

        if ("POST".equals(method) && "/api/v1/videos/{videoId}/plays".equals(path)) {
            requestOriginVerifier.verify(request);
            Object userId = StpUtil.getLoginIdDefaultNull();
            if (userId == null) {
                anonymousCsrfService.verify(readCookie(request, CONTEXT_COOKIE), request.getHeader(CSRF_HEADER));
            } else {
                sessionCsrfService.verify(request.getHeader(CSRF_HEADER));
                request.setAttribute(PLAY_USER_ID, userId.toString());
            }
            return true;
        }

        StpUtil.checkLogin();
        if (!isReadOnlyMethod(method)) {
            requestOriginVerifier.verify(request);
            sessionCsrfService.verify(request.getHeader(CSRF_HEADER));
        }
        return true;
    }

    private String getMatchedPath(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern == null ? request.getServletPath() : pattern.toString();
    }

    private boolean isPublicRead(String method, String path) {
        return ("GET".equals(method) || "HEAD".equals(method))
                && ("/api/v1/videos/feed".equals(path) || "/api/v1/auth/csrf".equals(path)
                    || "/api/v1/users/{userId}".equals(path) || "/api/v1/users/{userId}/videos".equals(path)
                    || "/api/v1/videos/{videoId}/playback".equals(path)
                    || "/api/v1/videos/ranking".equals(path)
                    || "/api/v1/comments/{root}/replies".equals(path)
                    || "/api/v1/videos/{videoId}/comments".equals(path));
    }

    private boolean isAnonymousWrite(String method, String path) {
        return "POST".equals(method)
                && ("/api/v1/auth/register".equals(path) || "/api/v1/auth/login".equals(path));
    }

    private boolean isReadOnlyMethod(String method) {
        return "GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method);
    }

    private String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private void ensureRequestId(HttpServletRequest request) {
        if (request.getAttribute("requestId") == null) {
            request.setAttribute("requestId", UUID.randomUUID().toString());
        }
    }
}
