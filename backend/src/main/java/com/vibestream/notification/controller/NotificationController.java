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

    @GetMapping("/position")
    public ResponseEntity<ApiResponse<NotificationListService.Position>> position(HttpServletRequest request) {
        return response(lists.position(StpUtil.getLoginIdAsLong()), request);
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

    private <T> ResponseEntity<ApiResponse<T>> response(
            T data, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "成功", data, (String) request.getAttribute("requestId")));
    }
}
