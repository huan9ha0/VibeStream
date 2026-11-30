package com.vibestream.video.mapper;

import lombok.Data;

@Data
public class VideoLikeState {

    // 表中存在这组用户、视频关系，就表示已点赞。
    private Long userId;
    private Long videoId;
}
