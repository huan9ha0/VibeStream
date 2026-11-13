package com.vibestream.video.playstats;

import java.time.LocalDate;

/**
 * dirty ZSET 中的一个北京时间自然日与视频组合。
 */
record PlayStatsDirtyMember(LocalDate playDate, long videoId) {

    String member() {
        return PlayStatsDates.member(playDate, videoId);
    }
}
