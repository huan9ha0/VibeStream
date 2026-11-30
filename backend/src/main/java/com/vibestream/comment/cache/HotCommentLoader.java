package com.vibestream.comment.cache;

import com.vibestream.comment.mapper.CommentListMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class HotCommentLoader {

    private final CommentListMapper comments;

    @Transactional(
            readOnly = true,
            isolation = Isolation.REPEATABLE_READ
    )
    public HotCommentCacheEntry load(long videoId) {
        Long count = comments.publishedVideoCount(videoId);

        if (count == null) {
            return new HotCommentCacheEntry(false, List.of());
        }

        var rows = comments.list(
                videoId,
                true,
                null,
                null,
                null,
                21
        );

        return new HotCommentCacheEntry(true, rows);
    }
}
