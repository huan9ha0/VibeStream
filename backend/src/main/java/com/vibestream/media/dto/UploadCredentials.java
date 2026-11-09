package com.vibestream.media.dto;

import java.time.Instant;
import java.util.Map;

public record UploadCredentials(String url, Instant expiresAt, Map<String, String> headers) {}
