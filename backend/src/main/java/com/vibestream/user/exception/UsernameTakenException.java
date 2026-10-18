package com.vibestream.user.exception;

public class UsernameTakenException extends RuntimeException {

    public UsernameTakenException(Throwable cause) {
        super("账号已被使用", cause);
    }
}