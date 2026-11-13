package com.vibestream.video.controller;

import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.common.interceptor.SecurityInterceptor;
import com.vibestream.video.exception.VideoNotFoundException;
import com.vibestream.video.playstats.PlayStatsService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;

@RestController
public class PlayStatsController {
    private static final String VISITOR_COOKIE = "vibestream_visitor";
    private static final Pattern VISITOR_ID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private final PlayStatsService stats;
    private final boolean cookieSecure;

    public PlayStatsController(PlayStatsService stats,
                              @Value("${app.security.cookie-secure:false}") boolean cookieSecure) {
        this.stats = stats;
        this.cookieSecure = cookieSecure;
    }

    @PostMapping("/api/v1/videos/{videoId}/plays")
    public ResponseEntity<Void> report(@PathVariable long videoId,
            @CookieValue(name=VISITOR_COOKIE, required=false) String visitor,
            @CookieValue(name="vibestream_csrf_context", defaultValue="") String context, HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new InvalidArgumentException("播放上报不接受查询参数");
        String userId = (String) request.getAttribute(SecurityInterceptor.PLAY_USER_ID);
        boolean issueCookie = userId == null && (visitor == null || !VISITOR_ID.matcher(visitor).matches());
        // 首次并发上报共享已验证的匿名上下文，生成相同访客身份。
        if (issueCookie) visitor = UUID.nameUUIDFromBytes(("vibestream-visitor:" + context)
                .getBytes(StandardCharsets.UTF_8)).toString();
        stats.report(videoId, userId == null ? "device:" + visitor : "user:" + userId);
        var response = ResponseEntity.noContent().cacheControl(CacheControl.noStore());
        if (issueCookie) {
            response.header(HttpHeaders.SET_COOKIE, ResponseCookie.from(VISITOR_COOKIE, visitor)
                    .httpOnly(true).secure(cookieSecure).sameSite("Lax").path("/api")
                    .maxAge(Duration.ofDays(365)).build().toString());
        }
        return response.build();
    }

    @ExceptionHandler(VideoNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> notFound(VideoNotFoundException error, HttpServletRequest request) {
        return ResponseEntity.status(404).cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>("VIDEO_NOT_FOUND", error.getMessage(), null, (String) request.getAttribute("requestId")));
    }
}
