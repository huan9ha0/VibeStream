package com.vibestream.user.dto;

public record MeResponse(
        String id,
        String username,
        String nickname,
        String bio,
        String avatarUrl
) {
}
