package com.vibestream.comment.dto;

import java.time.Instant;
import java.util.List;

public record CommentPage(List<Item> items, boolean hasMore, String nextCursor) {
    public record Item(String id, String content, Instant createdAt, Author author,
                       long likeCount, long replyCount) {}
    public record Author(String id, String nickname, String avatarUrl) {}
}
