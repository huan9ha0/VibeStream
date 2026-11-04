package com.vibestream.social.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

public record FollowListResponse(List<Item> items, Next next) {
    public record Item(String id, String nickname, String avatarUrl,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Boolean following) {}

    public record Next(Instant lastRelatedAt, String lastId) {}
}
