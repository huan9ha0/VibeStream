package com.vibestream.media.exception;

import com.vibestream.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice
@Order(-2)
public class SubmissionErrors {
    @ExceptionHandler(SubmissionException.class)
    ResponseEntity<ApiResponse<Void>> failed(SubmissionException e,HttpServletRequest request) {
        return ResponseEntity.status(e.getStatus()).body(new ApiResponse<>(e.getCode(),e.getMessage(),
                null,(String)request.getAttribute("requestId")));
    }
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiResponse<Void>> tooLarge(HttpServletRequest request) {
        boolean avatar = "PATCH".equalsIgnoreCase(request.getMethod())
                && "/api/v1/me".equals(request.getRequestURI());
        String message = avatar ? "头像不能超过 5 MiB" : "视频不能超过 100 MiB";
        return failed(new SubmissionException(413,"FILE_TOO_LARGE",message),request);
    }
}
