package com.vibestream.comment.service;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.Base64;

record CommentCursor(long likes, LocalDateTime time, long id) {
    String encode(long videoId, String sort) {
        String value = videoId + "|" + sort + "|" + likes + "|" + time + "|" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    static CommentCursor decode(String token, long videoId, String sort) {
        if (token == null) return null;
        if (token.length() > 2048) throw CommentListException.invalidCursor();
        try {
            String value = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            String[] parts = value.split("\\|", -1);
            if (parts.length != 5 || !Long.toString(videoId).equals(parts[0]) || !sort.equals(parts[1])) {
                throw CommentListException.invalidCursor();
            }
            var position = new CommentCursor(Long.parseLong(parts[2]), LocalDateTime.parse(parts[3]), Long.parseLong(parts[4]));
            if (position.id <= 0 || position.likes < 0 || position.time.getNano() % 1_000_000 != 0
                    || position.time.getYear() < 1000 || position.time.getYear() > 9999) {
                throw CommentListException.invalidCursor();
            }
            return position;
        } catch (IllegalArgumentException | DateTimeException invalid) {
            throw CommentListException.invalidCursor();
        }
    }
}
