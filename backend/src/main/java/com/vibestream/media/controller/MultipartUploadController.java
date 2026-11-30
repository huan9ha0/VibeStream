package com.vibestream.media.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.ApiResponse;
import com.vibestream.media.service.MultipartUploadService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/media/upload-tasks/{taskId}")
public class MultipartUploadController {
    private final MultipartUploadService uploads;

    @GetMapping("/parts")
    public ResponseEntity<ApiResponse<MultipartUploadService.Progress>> parts(@PathVariable long taskId, HttpServletRequest request) {
        return response(uploads.parts(StpUtil.getLoginIdAsLong(), taskId), request);
    }

    @PostMapping("/parts/urls")
    public ResponseEntity<ApiResponse<MultipartUploadService.SignedParts>> sign(@PathVariable long taskId,
            @RequestBody MultipartUploadService.SignRequest body, HttpServletRequest request) {
        return response(uploads.sign(StpUtil.getLoginIdAsLong(), taskId, body), request);
    }

    @PostMapping("/multipart/complete")
    public ResponseEntity<Void> complete(@PathVariable long taskId, @RequestBody MultipartUploadService.CompleteRequest body) {
        uploads.complete(StpUtil.getLoginIdAsLong(), taskId, body);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private <T> ResponseEntity<ApiResponse<T>> response(T data, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "成功", data, (String) request.getAttribute("requestId")));
    }
}
