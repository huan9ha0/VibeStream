package com.vibestream.media;

import com.vibestream.media.dto.CreateUploadTaskRequest;
import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.VideoUploadTaskMapper;
import com.vibestream.media.service.VideoUploadTaskService;
import com.vibestream.user.mapper.AppUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class VideoUploadMultipartCreationTest {
    private final VideoUploadTaskMapper tasks = mock(VideoUploadTaskMapper.class);
    private final S3Client storage = mock(S3Client.class);
    private final S3Presigner presigner = mock(S3Presigner.class);
    private final AppUserMapper users = mock(AppUserMapper.class, RETURNS_DEEP_STUBS);
    private final VideoUploadTaskService service =
            new VideoUploadTaskService(tasks, users, "bucket", presigner, storage);
    private final UUID requestId = UUID.randomUUID();
    private final CreateUploadTaskRequest request =
            new CreateUploadTaskRequest(requestId, "test.mp4", 20L * 1024 * 1024);
    private VideoUploadTaskMapper.Task initial;
    private VideoUploadTaskMapper.Task saved;

    @BeforeEach
    void setup() {
        initial = task(null);
        saved = task("rustfs-upload-id");
        when(users.findProfileById(7L).getStatus()).thenReturn(0);
        when(tasks.findByRequest(7L, requestId.toString())).thenReturn(initial);
        when(tasks.findOwned(7L, 42L)).thenReturn(saved);
        when(tasks.claimMultipartInitialization(42, 3)).thenReturn(1);
        when(storage.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                .thenReturn(CreateMultipartUploadResponse.builder().uploadId("rustfs-upload-id").build());
        when(tasks.saveMultipartUpload(42, 4, "rustfs-upload-id")).thenReturn(1);
    }

    @Test
    void createsMultipartAndReturnsOnlyPublicUploadFields() throws Exception {
        ReflectionTestUtils.setField(service, "multipartEnabled", true);
        when(tasks.findByRequest(7L, requestId.toString())).thenReturn(null, initial);
        when(tasks.insert(any())).thenReturn(1);
        var result = service.create(7, request);
        var inserted = org.mockito.ArgumentCaptor.forClass(VideoUploadTaskMapper.Task.class);
        verify(tasks).insert(inserted.capture());
        assertEquals("MULTIPART", inserted.getValue().getUploadMode());
        assertEquals(8 * 1024 * 1024, inserted.getValue().getPartSizeBytes());
        assertTrue(result.created());
        assertEquals("MULTIPART", result.upload().mode());
        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(service.response(result));
        assertFalse(json.contains("rustfs-upload-id"));
        assertFalse(new com.fasterxml.jackson.databind.ObjectMapper().readTree(json).path("upload").has("url"));
        verifyNoInteractions(presigner);
    }

    @Test
    void originalRequestReusesStoredUploadEvenWhenFlagIsOff() {
        ReflectionTestUtils.setField(service, "multipartEnabled", false);
        when(tasks.findByRequest(7L, requestId.toString())).thenReturn(saved);
        var result = service.create(7, request);
        assertFalse(result.created());
        assertEquals("MULTIPART", result.upload().mode());
        verifyNoInteractions(storage, presigner);
        verify(tasks, never()).claimMultipartInitialization(anyLong(), anyLong());
    }

    @Test
    void concurrentInitializationUsesWinner() {
        when(tasks.claimMultipartInitialization(42, 3)).thenReturn(0);
        assertEquals("MULTIPART", service.create(7, request).upload().mode());
        verifyNoInteractions(storage);
    }

    @Test
    void pendingInitializationReturnsRetryableErrorWithoutCreatingAgain() {
        when(tasks.claimMultipartInitialization(42, 3)).thenReturn(0);
        when(tasks.findOwned(7L, 42L)).thenReturn(initial);
        assertEquals("UPLOAD_INITIALIZING", assertThrows(SubmissionException.class,
                () -> service.create(7, request)).getCode());
        verifyNoInteractions(storage);
    }

    @Test
    void storageFailureReleasesOnlyOwnedInitialization() {
        when(storage.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                .thenThrow(SdkClientException.builder().message("timeout").build());
        assertEquals("STORAGE_UNAVAILABLE", assertThrows(SubmissionException.class,
                () -> service.create(7, request)).getCode());
        verify(tasks).releaseMultipartInitialization(42, 4);
    }

    @Test
    void lostLeaseAbortsUnadoptedSession() {
        when(tasks.saveMultipartUpload(42, 4, "rustfs-upload-id")).thenReturn(0);
        assertEquals("UPLOAD_TASK_CHANGED", assertThrows(SubmissionException.class,
                () -> service.create(7, request)).getCode());
        verify(storage).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
        verify(tasks).releaseMultipartInitialization(42, 4);
    }

    @Test
    void uncertainDatabaseWriteDoesNotAbortPossiblyAdoptedSession() {
        when(tasks.saveMultipartUpload(42, 4, "rustfs-upload-id"))
                .thenThrow(new DataAccessResourceFailureException("commit result unknown"));
        assertThrows(DataAccessResourceFailureException.class, () -> service.create(7, request));
        verify(storage, never()).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
    }

    private VideoUploadTaskMapper.Task task(String uploadId) {
        var task = new VideoUploadTaskMapper.Task();
        task.setId(42L);
        task.setUserId(7L);
        task.setRequestId(requestId.toString());
        task.setFileName(request.fileName());
        task.setExpectedSize(request.sizeBytes());
        task.setBucket("bucket");
        task.setObjectKey("uploads/tasks/7/test.mp4");
        task.setStatus("UPLOADING");
        task.setFresh(true);
        task.setExpiresAt(LocalDateTime.now(ZoneOffset.UTC).plusHours(24));
        task.setStateVersion(3L);
        task.setUploadMode("MULTIPART");
        task.setPartSizeBytes(8 * 1024 * 1024);
        task.setMultipartUploadId(uploadId);
        return task;
    }
}
