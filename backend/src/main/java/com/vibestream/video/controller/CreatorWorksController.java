package com.vibestream.video.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.video.service.CreatorWorksService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.Set;

@RestController
@RequiredArgsConstructor
public class CreatorWorksController {
    private final CreatorWorksService service;

    @GetMapping("/api/v1/users/{userId}/videos")
    public ResponseEntity<ApiResponse<CreatorWorksService.Page>> list(@PathVariable long userId,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) Instant lastPublishedAt,
            @RequestParam(required=false) Long lastId,HttpServletRequest request) {
        checkPageParams(request,"lastPublishedAt");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ApiResponse<>("OK","成功",
                service.list(userId,lastPublishedAt,lastId),(String)request.getAttribute("requestId")));
    }
    @GetMapping("/api/v1/me/liked-videos")
    public ResponseEntity<ApiResponse<CreatorWorksService.LikedPage>> likedVideos(
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) Instant lastLikedAt,
            @RequestParam(required=false) Long lastId,HttpServletRequest request) {
        checkPageParams(request,"lastLikedAt");
        var page = service.likedVideos(StpUtil.getLoginIdAsLong(),lastLikedAt,lastId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>("OK","成功",page,(String)request.getAttribute("requestId")));
    }

    @GetMapping("/api/v1/me/favorite-videos")
    public ResponseEntity<ApiResponse<CreatorWorksService.FavoritePage>> favoriteVideos(
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) Instant lastFavoritedAt,
            @RequestParam(required=false) Long lastId,HttpServletRequest request) {
        checkPageParams(request,"lastFavoritedAt");
        var page = service.favoriteVideos(StpUtil.getLoginIdAsLong(),lastFavoritedAt,lastId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>("OK","成功",page,(String)request.getAttribute("requestId")));
    }

    private static void checkPageParams(HttpServletRequest request,String timeField) {
        var allowed = Set.of(timeField,"lastId");
        for (var arg : request.getParameterMap().entrySet()) {
            if (!allowed.contains(arg.getKey()) || arg.getValue().length!=1 || arg.getValue()[0].isBlank())
                throw new InvalidArgumentException("列表翻页参数无效");
        }
    }

    @GetMapping(value="/api/v1/videos/{videoId}/playback", params="economy")
    public ResponseEntity<ApiResponse<?>> economy(@PathVariable long videoId,HttpServletRequest request) {
        var row=service.playable(videoId);
        String requestId=(String)request.getAttribute("requestId");
        if(row==null) return ResponseEntity.status(404).cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("VIDEO_NOT_FOUND","作品不存在或已不可见",null,requestId));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK","成功",service.economy(row),requestId));
    }

    @GetMapping("/api/v1/videos/{videoId}/playback")
    public ResponseEntity<ApiResponse<CreatorWorksService.Playback>> playback(@PathVariable long videoId,HttpServletRequest request) {
        var data=service.playback(videoId);
        String requestId=(String)request.getAttribute("requestId");
        if(data==null) return ResponseEntity.status(404).cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("VIDEO_NOT_FOUND","作品不存在或已不可见",null,requestId));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ApiResponse<>("OK","成功",data,requestId));
    }
}
