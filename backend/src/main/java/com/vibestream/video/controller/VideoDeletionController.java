package com.vibestream.video.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.ApiResponse;
import com.vibestream.video.service.VideoDeletionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/videos")
@RequiredArgsConstructor
public class VideoDeletionController {

    private final VideoDeletionService videoDeletionService;

    @DeleteMapping("/{videoId}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable long videoId, HttpServletRequest request) {
        boolean deleted = videoDeletionService.delete(
                StpUtil.getLoginIdAsLong(), videoId);
        if (!deleted) {
            return ResponseEntity.status(404).cacheControl(CacheControl.noStore()).body(
                    new ApiResponse<>("VIDEO_NOT_FOUND","作品不存在或不可操作",null,(String)request.getAttribute("requestId")));
        }
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
