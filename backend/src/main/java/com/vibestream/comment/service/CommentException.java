package com.vibestream.comment.service;

import org.springframework.http.HttpStatus;

public class CommentException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private CommentException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static CommentException invalidCursor() {
        return new CommentException(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "翻页位置无效，请从第一页重新加载");
    }

    static CommentException videoNotFound() {
        return new CommentException(HttpStatus.NOT_FOUND, "VIDEO_NOT_FOUND", "视频不存在或不可见");
    }

    static CommentException commentNotFound() {
        return new CommentException(HttpStatus.NOT_FOUND, "COMMENT_NOT_FOUND", "评论不存在或不可见");
    }

    static CommentException accountDisabled() {
        return new CommentException(HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED", "账号不可用");
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }

    public static CommentException busy() {
        return new CommentException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "SERVICE_UNAVAILABLE",
                "评论加载繁忙，请稍后重试"
        );
    }

}
