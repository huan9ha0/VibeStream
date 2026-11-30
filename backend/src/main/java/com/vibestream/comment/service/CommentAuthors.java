package com.vibestream.comment.service;

import com.vibestream.comment.dto.CommentPage;
import com.vibestream.media.service.MediaUrlService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CommentAuthors {
    private final MediaUrlService media;

    public CommentPage.Author view(long id, String nickname, String bucket, String objectKey) {
        String url = bucket == null || objectKey == null ? "/images/default-avatar.png"
                : media.createReadUrl(bucket, objectKey).url();
        return new CommentPage.Author(Long.toString(id), nickname, url);
    }
}
