package com.vibestream.video.job;

import com.vibestream.video.mapper.videolikecount.VideoLikeCountBucketMapper;
import com.vibestream.video.service.LikeCountMetrics;
import com.vibestream.video.service.LikeDirtyQueue;
import com.vibestream.video.service.VideoLikeCountService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/** 对账只修复「不在任何队列里」的脏视频，绝不碰正在等去抖的正常任务。 */
class LikeCountReconcilerTest {

    private VideoLikeCountBucketMapper bucketMapper;
    private LikeDirtyQueue queue;
    private VideoLikeCountService countService;
    private LikeCountMetrics metrics;
    private LikeCountReconciler reconciler;

    @BeforeEach
    void setUp() {
        bucketMapper = mock(VideoLikeCountBucketMapper.class);
        queue = mock(LikeDirtyQueue.class);
        countService = mock(VideoLikeCountService.class);
        metrics = mock(LikeCountMetrics.class);
        reconciler = new LikeCountReconciler(bucketMapper, queue, countService, metrics, 200, 500);
    }

    @Test
    void repairsOnlyVideosMissingFromQueues() {
        when(bucketMapper.selectDirtyVideoIds(0L)).thenReturn(List.of(1L, 2L, 3L));
        // 1、3 还在队列里（正常等待或处理中），只有 2 丢了事件。
        when(queue.missingFromQueues(List.of(1L, 2L, 3L))).thenReturn(List.of(2L));
        when(bucketMapper.selectDirtyVideoIds(3L)).thenReturn(List.of());

        reconciler.reconcile();

        verify(countService).refreshCount(2L);
        verify(countService, never()).refreshCount(1L);
        verify(countService, never()).refreshCount(3L);
        verify(metrics).addRepaired(1);
    }

    @Test
    void resetsCursorWhenScanReachesEnd() {
        when(bucketMapper.selectDirtyVideoIds(0L)).thenReturn(List.of(1L));
        when(queue.missingFromQueues(any())).thenReturn(List.of());
        when(bucketMapper.selectDirtyVideoIds(1L)).thenReturn(List.of());

        reconciler.reconcile();
        // 游标归零后，下一轮应再次从 0 开始扫描。
        reconciler.reconcile();

        verify(bucketMapper, times(2)).selectDirtyVideoIds(0L);
        verify(metrics, times(2)).addRepaired(0);
    }

    @Test
    void continuesAfterSingleFailure() {
        when(bucketMapper.selectDirtyVideoIds(0L)).thenReturn(List.of(1L, 2L));
        when(queue.missingFromQueues(any())).thenReturn(List.of(1L, 2L));
        when(bucketMapper.selectDirtyVideoIds(2L)).thenReturn(List.of());
        doThrow(new IllegalStateException("db down")).when(countService).refreshCount(1L);

        reconciler.reconcile();

        verify(countService).refreshCount(2L);
        verify(metrics).addRepaired(1);
    }

    @Test
    void doesNothingWhenNoDirtyVideo() {
        when(bucketMapper.selectDirtyVideoIds(0L)).thenReturn(List.of());

        reconciler.reconcile();

        verifyNoInteractions(countService);
        verify(metrics).addRepaired(0);
    }
}
