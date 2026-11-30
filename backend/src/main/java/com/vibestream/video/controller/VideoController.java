package com.vibestream.video.controller;

import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.video.dto.VideoFeedResponse;
import com.vibestream.video.service.VideoFeedService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/videos")
@RequiredArgsConstructor
public class VideoController {

    private final VideoFeedService videoFeedService;

    @GetMapping("/feed")
    public ResponseEntity<ApiResponse<VideoFeedResponse>> feed(
            @RequestParam(name = "lastPublishedAt", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            Instant lastPublishedAt,

            @RequestParam(name = "lastId", required = false)
            Long lastId,

            HttpServletRequest request) {

        String requestId = UUID.randomUUID().toString();
        request.setAttribute("requestId", requestId);

        for (var entry : request.getParameterMap().entrySet()) {
            String name = entry.getKey();
            String[] values = entry.getValue();

            if (!name.equals("lastPublishedAt") && !name.equals("lastId")) {
                throw new InvalidArgumentException("存在不支持的查询参数");
            }

            if (values.length != 1 || values[0].isBlank()) {
                throw new InvalidArgumentException("参数不能重复或为空");
            }
        }

        VideoFeedResponse data =
                videoFeedService.getFeed(lastPublishedAt, lastId);

        ApiResponse<VideoFeedResponse> body = new ApiResponse<>(
                "OK",
                "成功",
                data,
                requestId
        );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(body);
    }
}
