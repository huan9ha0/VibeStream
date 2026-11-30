package com.vibestream.media.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record CreateUploadTaskResponse(
        String taskId, String status, UploadCredentials upload,
        String videoFileId, Failure error
) {
    public record Failure(String code, String message, boolean retryable) {}
}
