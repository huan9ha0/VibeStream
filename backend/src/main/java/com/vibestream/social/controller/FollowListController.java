package com.vibestream.social.controller;

import com.vibestream.common.ApiResponse;
import com.vibestream.social.dto.FollowListResponse;
import com.vibestream.social.service.FollowListService;
import com.vibestream.social.service.FollowService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/me")
@RequiredArgsConstructor
public class FollowListController {
    private final FollowListService followListService;
    private final FollowService followService;

    @GetMapping("/following")
    public ResponseEntity<ApiResponse<FollowListResponse>> following(
            @RequestParam(required = false) Instant lastRelatedAt,
            @RequestParam(required = false) Long lastId,
            HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "成功",
                        followListService.following(lastRelatedAt, lastId),
                        (String) request.getAttribute("requestId")));
    }

    @GetMapping("/followers")
    public ResponseEntity<ApiResponse<FollowListResponse>> followers(
            @RequestParam(required = false) Instant lastRelatedAt,
            @RequestParam(required = false) Long lastId,
            HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "成功",
                        followListService.followers(lastRelatedAt, lastId),
                        (String) request.getAttribute("requestId")));
    }

    @DeleteMapping("/followers/{userId}")
    public ResponseEntity<Void> removeFollower(@PathVariable Long userId) {
        followService.removeFollower(userId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
