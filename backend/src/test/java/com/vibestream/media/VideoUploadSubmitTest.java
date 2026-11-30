package com.vibestream.media;

import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.VideoUploadTaskMapper;
import com.vibestream.media.service.VideoUploadTaskService;
import com.vibestream.user.mapper.AppUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class VideoUploadSubmitTest {
    private final VideoUploadTaskMapper tasks = mock(VideoUploadTaskMapper.class);
    private final S3Client storage = mock(S3Client.class);
    private final AppUserMapper users = mock(AppUserMapper.class, RETURNS_DEEP_STUBS);
    private final VideoUploadTaskService service = new VideoUploadTaskService(tasks, users,
            "bucket", mock(S3Presigner.class), storage);
    private VideoUploadTaskMapper.Task task;

    @BeforeEach
    void setup() {
        when(users.findProfileById(7L).getStatus()).thenReturn(0);
        task = new VideoUploadTaskMapper.Task();
        task.setId(42L); task.setStatus("UPLOADING"); task.setFresh(true);
        task.setStateVersion(0L); task.setExpectedSize(123L);
        task.setBucket("bucket"); task.setObjectKey("uploads/tasks/7/file.mp4");
        when(tasks.findOwned(7L, 42L)).thenReturn(task);
        when(storage.headObject(any(HeadObjectRequest.class))).thenReturn(
                HeadObjectResponse.builder().contentLength(123L).eTag("opaque-etag").build());
    }

    @Test void savesVersionedObjectAndQueues() {
        when(tasks.queue(7L, 42L, 0L, "opaque-etag", "测试文案")).thenReturn(1);
        service.submit(7L, 42L, "测试文案");
        verify(tasks).queue(7L, 42L, 0L, "opaque-etag", "测试文案");
    }
    @Test void repeatedSubmitDoesNotTouchStorage() {
        task.setStatus("QUEUED"); task.setCaption("测试文案");
        service.submit(7L, 42L, "测试文案");
        verifyNoInteractions(storage);
        verify(tasks, never()).queue(anyLong(), anyLong(), anyLong(), anyString(), anyString());
    }
    @Test void mismatchedSizeNeverQueues() {
        when(storage.headObject(any(HeadObjectRequest.class))).thenReturn(
                HeadObjectResponse.builder().contentLength(124L).eTag("etag").build());
        assertEquals("MEDIA_INVALID", assertThrows(SubmissionException.class,
                () -> service.submit(7L, 42L, "测试文案")).getCode());
        verify(tasks, never()).queue(anyLong(), anyLong(), anyLong(), anyString(), anyString());
    }
    @Test void cancellationDuringHeadIsNotOverwritten() {
        var cancelled = new VideoUploadTaskMapper.Task();
        cancelled.setStatus("CANCELLED"); cancelled.setFresh(true);
        when(tasks.findOwned(7L, 42L)).thenReturn(task, cancelled);
        when(tasks.queue(7L, 42L, 0L, "opaque-etag", "测试文案")).thenReturn(0);
        assertEquals("UPLOAD_TASK_CANCELLED", assertThrows(SubmissionException.class,
                () -> service.submit(7L, 42L, "测试文案")).getCode());
    }
    @Test void missingObjectIsNotQueued() {
        when(storage.headObject(any(HeadObjectRequest.class))).thenThrow(
                S3Exception.builder().statusCode(404).build());
        assertEquals("UPLOAD_NOT_COMPLETE", assertThrows(SubmissionException.class,
                () -> service.submit(7L, 42L, "测试文案")).getCode());
        verify(tasks, never()).queue(anyLong(), anyLong(), anyLong(), anyString(), anyString());
    }

    @Test void differentCaptionIsConflict() {
        task.setStatus("QUEUED"); task.setCaption("原文案");
        assertEquals("SUBMISSION_CONFLICT", assertThrows(SubmissionException.class,
                () -> service.submit(7L, 42L, "新文案")).getCode());
        verifyNoInteractions(storage);
    }
    @Test void publishedRetryIgnoresOriginalExpiry() {
        task.setStatus("PUBLISHED"); task.setCaption("测试文案"); task.setFresh(false);
        service.submit(7L, 42L, "  测试文案  ");
        verifyNoInteractions(storage);
    }
    @Test void failedRetryDoesNotRequeue() {
        task.setStatus("FAILED"); task.setCaption("测试文案");
        service.submit(7L, 42L, "测试文案");
        verifyNoInteractions(storage);
        verify(tasks, never()).queue(anyLong(), anyLong(), anyLong(), anyString(), anyString());
    }
    @Test void concurrentSameSubmissionIsAccepted() {
        var submitted = new VideoUploadTaskMapper.Task();
        submitted.setStatus("QUEUED"); submitted.setFresh(true); submitted.setCaption("测试文案");
        when(tasks.findOwned(7L, 42L)).thenReturn(task, submitted);
        service.submit(7L, 42L, "测试文案");
        verify(tasks).queue(7L, 42L, 0L, "opaque-etag", "测试文案");
    }
}
