package com.vibestream.comment.cache;

import com.vibestream.comment.mapper.CommentListMapper;

import java.util.List;

public record HotCommentCacheEntry(
        boolean videoExists,
        List<CommentListMapper.Row> rows
) {
}
