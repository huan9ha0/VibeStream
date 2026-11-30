package com.vibestream.video.mapper.viewer;

import lombok.Data;

@Data
public class VideoViewerRow {

    private Long videoId;
    private Boolean liked;
    private Boolean favorited;
    private Boolean followingAuthor;
}
