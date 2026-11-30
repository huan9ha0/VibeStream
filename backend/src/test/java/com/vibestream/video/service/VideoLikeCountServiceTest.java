package com.vibestream.video.service;

import com.vibestream.video.mapper.VideoLikeMapper;
import com.vibestream.video.mapper.videolikecount.VideoLikeCountBucket;
import com.vibestream.video.mapper.videolikecount.VideoLikeCountBucketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/** 增量汇总：部分推进安全，已删除视频清零但不加计数。 */
class VideoLikeCountServiceTest {

    private VideoLikeMapper likeMapper;
    private VideoLikeCountBucketMapper bucketMapper;
    private VideoLikeCountService service;

    @BeforeEach
    void setUp() {
        likeMapper = mock(VideoLikeMapper.class);
        bucketMapper = mock(VideoLikeCountBucketMapper.class);
        service = new VideoLikeCountService(likeMapper, bucketMapper);
        when(likeMapper.selectStatus(1L)).thenReturn(0);
    }

    private static VideoLikeCountBucket bucket(int partition, long delta) {
        var bucket = new VideoLikeCountBucket();
        bucket.setVideoId(1L);
        bucket.setPartitionId(partition);
        bucket.setDelta(delta);
        bucket.setDirty(delta == 0 ? 0 : 1);
        return bucket;
    }

    @Test
    void addsOnlyTheDeltaAndClearsThoseBuckets() {
        when(bucketMapper.selectBucketsForUpdate(1L))
                .thenReturn(List.of(bucket(0, 3), bucket(1, -1)));

        service.refreshCount(1L);

        // 只加增量（3 + -1 = 2），不再重算绝对值。
        verify(likeMapper).addLikeCount(1L, 2L);
        verify(bucketMapper).clearDeltas(1L, List.of(0, 1));
    }

    @Test
    void partialBucketsStillProgress() {
        // 只拿到 1 个桶（另一个被消费者锁住），依然累加，不清零未拿到的桶。
        when(bucketMapper.selectBucketsForUpdate(1L))
                .thenReturn(List.of(bucket(3, 5)));

        service.refreshCount(1L);

        verify(likeMapper).addLikeCount(1L, 5L);
        verify(bucketMapper).clearDeltas(1L, List.of(3));
    }

    @Test
    void doesNothingWhenNoDirtyBucket() {
        when(bucketMapper.selectBucketsForUpdate(1L)).thenReturn(List.of());

        service.refreshCount(1L);

        verify(likeMapper, never()).addLikeCount(anyLong(), anyLong());
        verify(bucketMapper, never()).clearDeltas(anyLong(), anyList());
    }

    @Test
    void netZeroDeltaSkipsVideoUpdateButStillClears() {
        // +1 与 -1 在同一轮相互抵消：不必更新 video，但要清零否则会被反复扫描。
        when(bucketMapper.selectBucketsForUpdate(1L))
                .thenReturn(List.of(bucket(0, 1), bucket(1, -1)));

        service.refreshCount(1L);

        verify(likeMapper, never()).addLikeCount(anyLong(), anyLong());
        verify(bucketMapper).clearDeltas(1L, List.of(0, 1));
    }

    @Test
    void deletedVideoClearsDeltasWithoutUpdatingCount() {
        when(likeMapper.selectStatus(1L)).thenReturn(1);
        when(bucketMapper.selectBucketsForUpdate(1L))
                .thenReturn(List.of(bucket(0, 4)));

        service.refreshCount(1L);

        verify(likeMapper, never()).addLikeCount(anyLong(), anyLong());
        verify(bucketMapper).clearDeltas(1L, List.of(0));
    }
}
