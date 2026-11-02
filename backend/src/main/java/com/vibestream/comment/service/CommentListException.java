package com.vibestream.comment.service;

import org.springframework.http.HttpStatus;

public class CommentListException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private CommentListException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static CommentListException invalidCursor() {
        return new CommentListException(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "翻页位置无效，请从第一页重新加载");
    }

    static CommentListException videoNotFound() {
        return new CommentListException(HttpStatus.NOT_FOUND, "VIDEO_NOT_FOUND", "视频不存在或不可见");
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }
}
