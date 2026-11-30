package com.vibestream.media;

import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.VideoUploadTaskMapper;
import com.vibestream.media.service.MultipartUploadService;
import com.vibestream.user.mapper.AppUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MultipartUploadServiceTest {
    private final VideoUploadTaskMapper tasks = mock(VideoUploadTaskMapper.class);
    private final AppUserMapper users = mock(AppUserMapper.class, RETURNS_DEEP_STUBS);
    private final S3Client storage = mock(S3Client.class);
    private final S3Presigner signer = mock(S3Presigner.class);
    private final MultipartUploadService service = new MultipartUploadService(tasks, users, storage, signer);
    private final VideoUploadTaskMapper.Task task = new VideoUploadTaskMapper.Task();
    private final List<MultipartUploadService.PartTag> manifest = List.of(
            new MultipartUploadService.PartTag(1, "first"), new MultipartUploadService.PartTag(2, "last"));

    @BeforeEach void setup() {
        when(users.findProfileById(7L).getStatus()).thenReturn(0);
        task.setId(42L); task.setUserId(7L); task.setStatus("UPLOADING"); task.setFresh(true);
        task.setUploadMode("MULTIPART"); task.setMultipartUploadId("upload"); task.setPartSizeBytes(8 * 1024 * 1024);
        task.setExpectedSize(9L * 1024 * 1024); task.setBucket("bucket"); task.setObjectKey("key");
        when(tasks.findOwned(7L,42L)).thenReturn(task);
    }

    @Test void cannotSignAnotherUsersTask() {
        assertEquals("UPLOAD_TASK_NOT_FOUND", assertThrows(SubmissionException.class,
                () -> service.sign(7,99,new MultipartUploadService.SignRequest(List.of(1)))).getCode());
        verifyNoInteractions(storage, signer);
    }

    @Test void partNumberCannotExceedFile() {
        assertThrows(InvalidArgumentException.class,
                () -> service.sign(7,42,new MultipartUploadService.SignRequest(List.of(3))));
        verifyNoInteractions(storage, signer);
    }

    @Test void wrongPartSizeNeverReachesComplete() {
        when(storage.headObject(any(HeadObjectRequest.class))).thenThrow(S3Exception.builder().statusCode(404).build());
        when(storage.listParts(any(ListPartsRequest.class))).thenReturn(ListPartsResponse.builder().parts(
                Part.builder().partNumber(1).eTag("first").size(8L*1024*1024).build(),
                Part.builder().partNumber(2).eTag("last").size(1L).build()).build());
        assertThrows(InvalidArgumentException.class,
                () -> service.complete(7,42,new MultipartUploadService.CompleteRequest(manifest)));
        verify(storage, never()).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
        verify(tasks, never()).markMultipartComplete(anyLong(),anyLong(),anyString());
    }

    @Test void completedObjectRecoversLostDatabaseConfirmation() {
        when(storage.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder()
                .contentLength(task.getExpectedSize()).eTag("merged").build());
        when(tasks.markMultipartComplete(7,42,"merged")).thenReturn(1);
        service.complete(7,42,new MultipartUploadService.CompleteRequest(List.of()));
        verify(tasks).markMultipartComplete(7,42,"merged");
        verify(storage,never()).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
    }
}
