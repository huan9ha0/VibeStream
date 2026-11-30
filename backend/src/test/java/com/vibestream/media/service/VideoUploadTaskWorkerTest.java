package com.vibestream.media.service;

import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.MediaWorkMapper;
import com.vibestream.media.mapper.UploadMapper;
import com.vibestream.notification.service.NotificationWriteService;
import com.vibestream.user.mapper.AppUserMapper;
import com.vibestream.video.mapper.VideoPublishMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import static org.mockito.Mockito.*;

class VideoUploadTaskWorkerTest {
    final MediaWorkMapper work = mock(MediaWorkMapper.class);
    final UploadMapper uploads = mock(UploadMapper.class);
    final VideoPublishMapper videos = mock(VideoPublishMapper.class);
    final NotificationWriteService notifications = mock(NotificationWriteService.class);
    final SubmittedVideoProcessor processor = mock(SubmittedVideoProcessor.class);
    final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    final AppUserMapper users = mock(AppUserMapper.class, RETURNS_DEEP_STUBS);
    final io.micrometer.core.instrument.MeterRegistry registry =
            new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    final MediaWorkMapper.Job job = new MediaWorkMapper.Job(5, 2, "bucket", "key", "etag", "x.mp4",
            100, "测试", 1, 0, false, "trace-1");
    final com.vibestream.media.service.UploadMetrics metrics =
            new com.vibestream.media.service.UploadMetrics(registry);
    final VideoUploadTaskWorker worker = new VideoUploadTaskWorker(work, uploads, videos, users, notifications,
            processor, new TransactionTemplate(manager), metrics);

    @BeforeEach void setup() {
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(work.queued()).thenReturn(job);
        when(work.claim(job)).thenReturn(1);
    }

    @Test void staleWorkerRollsBackWithoutResultNotification() throws Exception {
        when(processor.process(job)).thenReturn(new SubmittedVideoProcessor.Output(9, 10,
                new VideoProbe.Info(1000, 32, 16), 50, 32, 16));
        when(users.findProfileById(2L).getStatus()).thenReturn(0);
        when(uploads.ready(9, 100, 1000, 32, 16)).thenReturn(1);
        when(uploads.readyAvatar(10, "image/jpeg", 50, 32, 16)).thenReturn(1);
        when(uploads.associate(anyLong())).thenReturn(1);
        when(videos.publishWithCover(2, 9, 10, "测试")).thenReturn(1);
        when(videos.idByFile(9)).thenReturn(50L);
        when(work.published(5, 2, 50, 9, 10)).thenReturn(0);
        worker.runOne();
        verify(manager).rollback(any());
        verifyNoInteractions(notifications);
    }

    @Test void temporaryFailureOnlyRequeues() throws Exception {
        when(processor.process(job)).thenThrow(new java.io.IOException("temporary"));
        worker.runOne();
        verify(work).retry(5, 2, "SERVICE_UNAVAILABLE");
        verifyNoInteractions(notifications);
    }

    @Test void finalFailureWritesOneResultAtNewVersion() throws Exception {
        when(processor.process(job)).thenThrow(new SubmissionException(422, "MEDIA_INVALID", "格式不合法"));
        when(work.failed(5, 2, "MEDIA_INVALID")).thenReturn(1);
        worker.runOne();
        verify(notifications).videoProcessingFailed(2, 5, 3, "MEDIA_INVALID");
    }
}
