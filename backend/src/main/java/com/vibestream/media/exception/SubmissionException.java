package com.vibestream.media.exception;

import lombok.Getter;

@Getter
public class SubmissionException extends RuntimeException {
    private final int status;
    private final String code;

    public SubmissionException(int status, String code, String message) {
        super(message);
        this.status=status;
        this.code=code;
    }
}
