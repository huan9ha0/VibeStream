package com.vibestream.common.exception;

public class CsrfInvalidException extends RuntimeException {

    public CsrfInvalidException() {
        super("请求校验失败，请刷新后重试");
    }
}