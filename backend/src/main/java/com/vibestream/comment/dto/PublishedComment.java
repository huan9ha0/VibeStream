package com.vibestream.comment.dto;

public record PublishedComment(CommentPage.Item comment, long commentCount, Long rootReplyCount) {}
