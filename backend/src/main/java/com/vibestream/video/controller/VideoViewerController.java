package com.vibestream.video.controller;

import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.video.dto.VideoViewerResponse;
import com.vibestream.video.service.VideoViewerService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/videos")
@RequiredArgsConstructor
public class VideoViewerController {

    private final VideoViewerService videoViewerService;

    @GetMapping("/viewer-states")
    public ApiResponse<VideoViewerResponse> getViewerStates(
            @RequestParam(value = "videoIds", required = false) String rawVideoIds,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        response.setHeader("Cache-Control", "no-store");
        validateQueryParameters(request.getParameterMap());
        List<Long> videoIds = parseVideoIds(rawVideoIds);
        String requestId = (String) request.getAttribute("requestId");
        return new ApiResponse<>("OK", "成功", videoViewerService.getViewerStates(videoIds), requestId);
    }

    private void validateQueryParameters(Map<String, String[]> parameters) {
        if (parameters.size() != 1 || !parameters.containsKey("videoIds")
                || parameters.get("videoIds") == null || parameters.get("videoIds").length != 1) {
            throw new InvalidArgumentException("仅允许提供一个videoIds参数");
        }
    }

    private List<Long> parseVideoIds(String rawVideoIds) {
        if (rawVideoIds == null || rawVideoIds.isBlank()) {
            throw new InvalidArgumentException("videoIds不能为空");
        }
        String[] values = rawVideoIds.split(",", -1);
        if (values.length < 1 || values.length > 5) {
            throw new InvalidArgumentException("videoIds必须包含1到5个ID");
        }
        try {
            return Arrays.stream(values)
                    .map(String::trim)
                    .map(this::parsePositiveLong)
                    .toList();
        } catch (NumberFormatException exception) {
            throw new InvalidArgumentException("videoIds必须为正Long整数");
        }
    }

    private Long parsePositiveLong(String value) {
        if (!value.matches("[0-9]+")) {
            throw new NumberFormatException("videoId格式错误");
        }
        return Long.parseLong(value);
    }
}
