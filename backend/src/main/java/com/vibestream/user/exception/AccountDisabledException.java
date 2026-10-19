package com.vibestream.user.exception;

public class AccountDisabledException extends RuntimeException {

    public AccountDisabledException() {
        super("账号已停用");
    }
}