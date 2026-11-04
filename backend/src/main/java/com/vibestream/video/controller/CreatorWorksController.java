package com.vibestream.video.controller;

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
        for(var arg:request.getParameterMap().entrySet()) {
            if(!Set.of("lastPublishedAt","lastId").contains(arg.getKey()) || arg.getValue().length!=1 || arg.getValue()[0].isBlank())
                throw new InvalidArgumentException("作品列表参数无效");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ApiResponse<>("OK","成功",
                service.list(userId,lastPublishedAt,lastId),(String)request.getAttribute("requestId")));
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
