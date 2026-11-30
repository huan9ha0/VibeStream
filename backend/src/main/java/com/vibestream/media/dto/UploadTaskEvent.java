package com.vibestream.media.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UploadTaskEvent(
        String status,
        String videoFileId,
        CreateUploadTaskResponse.Failure error
) {}
