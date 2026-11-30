package com.vibestream.social.exception;

public class CannotFollowSelfException extends RuntimeException {
    public CannotFollowSelfException() {
        super("不能关注自己");
    }
}
