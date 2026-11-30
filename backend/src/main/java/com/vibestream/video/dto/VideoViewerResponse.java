package com.vibestream.video.dto;

import java.util.List;

public record VideoViewerResponse(
        List<Item> items
) {

    public record Item(
            String videoId,
            boolean liked,
            boolean favorited,
            boolean followingAuthor
    ) {
    }
}
