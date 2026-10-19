package com.vibestream.common.exception;

import com.vibestream.common.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.UUID;

@RestControllerAdvice
@Order(-1)
public class SecurityExceptionHandler {

    @ExceptionHandler(CsrfInvalidException.class)
    public ResponseEntity<ApiResponse<Void>> handleCsrfInvalid(
            CsrfInvalidException exception,
            HttpServletRequest request) {
        String requestId = (String) request.getAttribute("requestId");
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
            request.setAttribute("requestId", requestId);
        }
        ApiResponse<Void> body = new ApiResponse<>(
                "CSRF_INVALID",
                exception.getMessage(),
                null,
                requestId
        );
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .cacheControl(CacheControl.noStore())
                .body(body);
    }
}