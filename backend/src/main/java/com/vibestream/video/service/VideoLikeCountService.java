package com.vibestream.video.service;

import com.vibestream.video.mapper.VideoLikeMapper;
import com.vibestream.video.mapper.videolikecount.VideoLikeCountBucketMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class VideoLikeCountService {

    private final VideoLikeMapper likeMapper;
    private final VideoLikeCountBucketMapper bucketMapper;

    /**
     * 把该视频的未汇总增量加到展示计数上，然后清零已汇总的桶。
     *
     * <p>增量语义让汇总可以「拿几个算几个」：被消费者锁住的桶本轮跳过，
     * 其增量保留到下一轮继续累加，因此不需要校验是否拿全，也不会算出错误总数。
     */
    @Transactional(rollbackFor = Exception.class)
    public void refreshCount(Long videoId) {
        Integer status = likeMapper.selectStatus(videoId);
        if (status == null) {
            throw new IllegalStateException("汇总目标视频不存在，videoId=" + videoId);
        }

        // SKIP LOCKED：正在被消费者写入的桶不阻塞等待，跳过即可。
        var buckets = bucketMapper.selectBucketsForUpdate(videoId);
        if (buckets.isEmpty()) {
            return;
        }

        long delta = buckets.stream()
                .mapToLong(bucket -> bucket.getDelta() == null ? 0L : bucket.getDelta())
                .sum();

        // 已删除的视频不再更新展示数量，但仍要清零增量，否则会被反复扫描。
        if (status == 0 && delta != 0) {
            likeMapper.addLikeCount(videoId, delta);
        }

        // 只清零本轮读到并锁定的桶；跳过的桶保留增量，下一轮继续。
        var partitionIds = buckets.stream()
                .map(bucket -> bucket.getPartitionId())
                .toList();
        bucketMapper.clearDeltas(videoId, partitionIds);
    }
}
