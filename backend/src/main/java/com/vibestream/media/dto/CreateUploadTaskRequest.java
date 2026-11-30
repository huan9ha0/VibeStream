package com.vibestream.media.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CreateUploadTaskRequest(
        @NotNull(message = "请求编号不能为空")
        UUID requestId,
        @NotBlank(message = "文件名不能为空")
        @Size(max = 255, message = "文件名不能超过255个字符")
        String fileName,
        @NotNull(message = "文件大小不能为空")
        @Positive(message = "文件大小必须大于0")
        Long sizeBytes
) {}
