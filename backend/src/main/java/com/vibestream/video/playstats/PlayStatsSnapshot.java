package com.vibestream.video.playstats;

import java.time.LocalDate;

/**
 * 某日某视频在 Redis 中的绝对累计值快照。
 *
 * <p>PV 由 INCR 累加，UV 由 HyperLogLog 估算；两者都只增不减，
 * 因此数据库侧可以用 GREATEST 安全合并。</p>
 */
record PlayStatsSnapshot(LocalDate playDate, long videoId, long pv, long uv) {

    String member() {
        return PlayStatsDates.member(playDate, videoId);
    }
}
