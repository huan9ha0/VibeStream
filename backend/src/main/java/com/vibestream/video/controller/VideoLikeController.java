package com.vibestream.video.controller;

import com.vibestream.common.ApiResponse;
import com.vibestream.video.dto.VideoLikeResponse;
import com.vibestream.video.service.VideoLikeService;
import com.vibestream.video.service.VideoLikeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/v1/videos")
@RequiredArgsConstructor
public class VideoLikeController {

    private final VideoLikeService videoLikeService;

    @RequestMapping(
            value = "/{videoId}/like",
            method = {RequestMethod.PUT, RequestMethod.DELETE}
    )
    @ResponseStatus(HttpStatus.ACCEPTED)
    public CompletableFuture<ApiResponse<VideoLikeResponse>> changeLike(
            @PathVariable("videoId") Long videoId,
            @RequestHeader("X-Operation-Id") String operationId,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        boolean liked = "PUT".equals(request.getMethod());
        String requestId = (String) request.getAttribute("requestId");
        response.setHeader("Cache-Control", "no-store");

        return videoLikeService.submit(videoId, operationId, liked)
                .thenApply(data -> new ApiResponse<>(
                        "ACCEPTED",
                        "操作已接收",
                        data,
                        requestId
                ));
    }
}
