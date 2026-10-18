package com.vibestream.user.exception;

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
@Order(0)
public class UserExceptionHandler {

    @ExceptionHandler(UsernameTakenException.class)
    public ResponseEntity<ApiResponse<Void>> handleUsernameTaken(
            UsernameTakenException exception,
            HttpServletRequest request) {

        String requestId = (String) request.getAttribute("requestId");
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
            request.setAttribute("requestId", requestId);
        }

        ApiResponse<Void> body = new ApiResponse<>(
                "USERNAME_TAKEN",
                "账号已被使用",
                null,
                requestId
        );
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .cacheControl(CacheControl.noStore())
                .body(body);
    }
}