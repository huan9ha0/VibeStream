package com.vibestream.social.exception;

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
public class FollowExceptionHandler {

    @ExceptionHandler(CannotFollowSelfException.class)
    public ResponseEntity<ApiResponse<Void>> cannotFollowSelf(
            CannotFollowSelfException exception, HttpServletRequest request) {
        return response(HttpStatus.UNPROCESSABLE_ENTITY, "CANNOT_FOLLOW_SELF", exception.getMessage(), request);
    }

    @ExceptionHandler(UserUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> userUnavailable(
            UserUnavailableException exception, HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "USER_UNAVAILABLE", exception.getMessage(), request);
    }

    private ResponseEntity<ApiResponse<Void>> response(
            HttpStatus status, String code, String message, HttpServletRequest request) {
        String requestId = (String) request.getAttribute("requestId");
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
            request.setAttribute("requestId", requestId);
        }
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>(code, message, null, requestId));
    }
}
