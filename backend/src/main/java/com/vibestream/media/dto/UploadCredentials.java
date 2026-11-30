package com.vibestream.media.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UploadCredentials(
        String url, Instant expiresAt, Map<String, String> headers,
        String mode, Integer partSizeBytes
) {
    public UploadCredentials(String url, Instant expiresAt, Map<String, String> headers) {
        this(url, expiresAt, headers, "SINGLE", null);
    }

    public static UploadCredentials multipart(int partSizeBytes) {
        return new UploadCredentials(null, null, null, "MULTIPART", partSizeBytes);
    }
}
