package com.vibestream.social.controller;

import com.vibestream.common.ApiResponse;
import com.vibestream.social.service.FollowService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/me/following/{userId}")
@RequiredArgsConstructor
public class FollowController {

    private final FollowService followService;

    public record FollowState(boolean following) {}

    @GetMapping
    public ResponseEntity<ApiResponse<FollowState>> getFollowing(
            @PathVariable Long userId, HttpServletRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "成功",
                        new FollowState(followService.isFollowing(userId)),
                        (String) request.getAttribute("requestId")));
    }

    @PutMapping
    public ResponseEntity<Void> follow(@PathVariable Long userId) {
        followService.setFollowing(userId, true);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @DeleteMapping
    public ResponseEntity<Void> unfollow(@PathVariable Long userId) {
        followService.setFollowing(userId, false);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
