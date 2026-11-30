package com.vibestream.user.dto;

import java.time.Instant;

public record LoginResponse(
        User user,
        Instant sessionExpiresAt,
        String csrfToken
) {

    public record User(
            String id,
            String nickname
    ) {
    }
}