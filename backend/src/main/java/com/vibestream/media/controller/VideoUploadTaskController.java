package com.vibestream.media.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.ApiResponse;
import com.vibestream.media.dto.CreateUploadTaskRequest;
import com.vibestream.media.dto.SubmitUploadTaskRequest;
import com.vibestream.media.dto.CreateUploadTaskResponse;
import com.vibestream.media.service.VideoUploadTaskService;
import com.vibestream.media.service.UploadTaskEventService;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class VideoUploadTaskController {
    private final VideoUploadTaskService tasks;
    private final UploadTaskEventService events;

    @PostMapping(value = "/api/v1/media/upload-tasks", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<CreateUploadTaskResponse>> create(
            @Valid @RequestBody CreateUploadTaskRequest body, HttpServletRequest request) {
        var creation = tasks.create(StpUtil.getLoginIdAsLong(), body);
        return ResponseEntity.status(creation.created() ? 201 : 200)
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("OK", "成功", tasks.response(creation),
                        (String) request.getAttribute("requestId")));
    }

    @PostMapping(value = "/api/v1/media/upload-tasks/{taskId}/submit", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> submit(@PathVariable long taskId,
                                       @Valid @RequestBody SubmitUploadTaskRequest body) {
        long userId = StpUtil.getLoginIdAsLong();
        tasks.submit(userId, taskId, body.caption());
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping(value = "/api/v1/media/upload-tasks/{taskId}/events",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> events(@PathVariable long taskId) {
        var emitter = events.subscribe(StpUtil.getLoginIdAsLong(), taskId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering", "no").body(emitter);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> invalid(MethodArgumentNotValidException exception,
                                                     HttpServletRequest request) {
        var error = exception.getBindingResult().getFieldError();
        String message = error == null ? "请求参数无效" : error.getDefaultMessage();
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("INVALID_ARGUMENT", message, null,
                        (String) request.getAttribute("requestId")));
    }
}
