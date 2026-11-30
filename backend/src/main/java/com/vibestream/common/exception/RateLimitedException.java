package com.vibestream.common.exception;

/** 请求频率超过允许值；由全局异常处理器映射为 429。 */
public class RateLimitedException extends RuntimeException {

    public RateLimitedException(String message) {
        super(message);
    }
}
