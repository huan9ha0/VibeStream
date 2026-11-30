package com.vibestream.social.exception;

public class UserUnavailableException extends RuntimeException {
    public UserUnavailableException() {
        super("目标账号不可用");
    }
}
