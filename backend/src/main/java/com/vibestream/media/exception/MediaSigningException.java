package com.vibestream.media.exception;

public class MediaSigningException extends RuntimeException {

    public MediaSigningException(Throwable cause) {
        super("生成文件访问地址失败", cause);
    }
}