package com.vibestream.video.job;

import com.vibestream.video.service.LikeDirtyQueue;
import com.vibestream.video.service.VideoLikeCountService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/** 租约语义：成功才释放，失败保留租约等看门狗回收。 */
class LikeCountAggregatorTest {

    private LikeDirtyQueue queue;
    private VideoLikeCountService countService;
    private LikeCountAggregator aggregator;

    @BeforeEach
    void setUp() {
        queue = mock(LikeDirtyQueue.class);
        countService = mock(VideoLikeCountService.class);
        aggregator = new LikeCountAggregator(queue, countService, 1, 20, 200, 500);
    }

    @Test
    void completesEveryClaimedVideo() {
        when(queue.claimDue(20)).thenReturn(List.of(7L, 8L));

        aggregator.processOnce();

        verify(countService).refreshCount(7L);
        verify(countService).refreshCount(8L);
        verify(queue).complete(7L);
        verify(queue).complete(8L);
    }

    @Test
    void failedAggregationKeepsLeaseForWatchdog() {
        when(queue.claimDue(20)).thenReturn(List.of(7L, 8L));
        doThrow(new IllegalStateException("db down")).when(countService).refreshCount(7L);

        aggregator.processOnce();

        // 失败的不释放租约（等看门狗），成功照常释放，且不影响同批其他视频。
        verify(queue, never()).complete(7L);
        verify(queue).complete(8L);
    }

    @Test
    void sleepsWhenNothingDue() {
        when(queue.claimDue(20)).thenReturn(List.of());
        when(queue.millisUntilNextDue(anyLong())).thenReturn(0L);

        aggregator.processOnce();

        verifyNoInteractions(countService);
        verify(queue, never()).complete(anyLong());
    }

    @Test
    void watchdogRequeuesExpiredLeases() {
        when(queue.requeueExpired(500)).thenReturn(3);

        aggregator.requeueExpired();

        verify(queue).requeueExpired(500);
    }
}
