package com.vibestream.common.interceptor;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.security.AnonymousCsrfService;
import com.vibestream.common.security.RequestOriginVerifier;
import com.vibestream.common.security.SessionCsrfService;
import jakarta.servlet.DispatcherType;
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
    private static final String ASYNC_CHECKED_HANDLER_ATTRIBUTE =
            SecurityInterceptor.class.getName() + ".ASYNC_CHECKED_HANDLER";

    private final AnonymousCsrfService anonymousCsrfService;
    private final SessionCsrfService sessionCsrfService;
    private final RequestOriginVerifier requestOriginVerifier;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        ensureRequestId(request);

        if (request.getDispatcherType() == DispatcherType.ASYNC
                && handlerMethod.equals(request.getAttribute(ASYNC_CHECKED_HANDLER_ATTRIBUTE))) {
            return true;
        }

        request.removeAttribute(ASYNC_CHECKED_HANDLER_ATTRIBUTE);
        if (!checkAccess(request)) {
            return false;
        }
        request.setAttribute(ASYNC_CHECKED_HANDLER_ATTRIBUTE, handlerMethod);
        return true;
    }

    private boolean checkAccess(HttpServletRequest request) {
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

        // 会话已失效时，允许退出接口继续清理登录 Cookie。
        if ("POST".equals(method)
                && "/api/v1/auth/logout".equals(path)
                && !StpUtil.isLogin()) {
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
        Object existing = request.getAttribute("requestId");
        String requestId = existing != null ? existing.toString() : UUID.randomUUID().toString();
        request.setAttribute("requestId", requestId);
        // 放进 MDC，日志格式里带出来，便于按一次请求查询全部日志。
        org.slf4j.MDC.put("requestId", requestId);
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        org.slf4j.MDC.remove("requestId");
    }
}
