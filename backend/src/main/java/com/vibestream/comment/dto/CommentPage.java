package com.vibestream.comment.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

public record CommentPage(List<Item> items, String nextCursor,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Long commentCount) {
    public record Item(String id, String content, Instant createdAt, Author author,
                       long likeCount, long replyCount,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String replyToNickname,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String replyToCommentId) {}
    public record Replies(List<Item> items, String nextCursor) {}
    public record Author(String id, String nickname, String avatarUrl) {}
}
