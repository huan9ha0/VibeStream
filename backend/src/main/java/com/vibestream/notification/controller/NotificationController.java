package com.vibestream.notification.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.ApiResponse;
import com.vibestream.notification.service.NotificationListService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/notifications")
@RequiredArgsConstructor
public class NotificationController {
    private final NotificationListService lists;
    private final com.vibestream.notification.service.NotificationEvents events;

    @GetMapping(value = "/events", produces = org.springframework.http.MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.SseEmitter> events() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no")
                .body(events.subscribe(StpUtil.getLoginIdAsLong()));
    }

    @PostMapping("/open")
    public ResponseEntity<ApiResponse<NotificationListService.Page>> open(HttpServletRequest request) {
        return response(lists.open(StpUtil.getLoginIdAsLong()), request);
    }

    @GetMapping
    public ResponseEntity<ApiResponse<NotificationListService.Page>> next(
            @RequestParam String cursor, HttpServletRequest request) {
        return response(lists.next(StpUtil.getLoginIdAsLong(), cursor), request);
    }

    private ResponseEntity<ApiResponse<NotificationListService.Page>> response(
            NotificationListService.Page page, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "成功", page, (String) request.getAttribute("requestId")));
    }
}
