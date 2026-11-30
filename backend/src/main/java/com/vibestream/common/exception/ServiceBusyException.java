package com.vibestream.common.exception;

/** 系统当前处理不过来（积压过多），由全局异常处理器映射为 503。 */
public class ServiceBusyException extends RuntimeException {

    public ServiceBusyException(String message) {
        super(message);
    }
}
