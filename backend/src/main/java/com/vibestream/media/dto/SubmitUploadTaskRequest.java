package com.vibestream.media.dto;

import jakarta.validation.constraints.NotBlank;

public record SubmitUploadTaskRequest(
        @NotBlank(message = "投稿文案不能为空") String caption
) {}
