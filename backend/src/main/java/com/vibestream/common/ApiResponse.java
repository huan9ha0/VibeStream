package com.vibestream.common;

public record ApiResponse<T>(
        String code,
        String message,
        T data,
        String requestId
) {
}
