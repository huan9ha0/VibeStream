package com.vibestream.media.service;

import com.vibestream.media.mapper.VideoUploadTaskMapper;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import java.time.Duration;
import java.time.Instant;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class MultipartUploadCleanupTest {
    private final S3Client storage=mock(S3Client.class);
    private final VideoUploadTaskMapper tasks=mock(VideoUploadTaskMapper.class);
    private final MultipartUploadCleanup cleanup=new MultipartUploadCleanup(storage,"bucket",tasks);
    private final String key="uploads/tasks/7/source.mp4";

    private S3Object object(String key,String etag,long ageMinutes) {
        return S3Object.builder().key(key).eTag(etag)
                .lastModified(Instant.now().minus(Duration.ofMinutes(ageMinutes))).build();
    }

    @Test void keepsActiveTaskAndFinalDirectory() {
        when(storage.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(ListObjectsV2Response.builder()
                .contents(object(key,"old",60),object("uploads/videos/7/final.mp4","final",3000)).build());
        when(tasks.sourceCleanupDecision("bucket",key)).thenReturn(new VideoUploadTaskMapper.SourceCleanupDecision(false,false));
        cleanup.cleanSources();
        verify(storage,never()).headObject(any(HeadObjectRequest.class));
        verify(storage,never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test void keepsReferencesAndYoungObjects() {
        when(storage.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(ListObjectsV2Response.builder()
                .contents(object(key,"old",60),object("uploads/tasks/7/new.mp4","new",1)).build());
        when(tasks.sourceCleanupDecision("bucket",key)).thenReturn(new VideoUploadTaskMapper.SourceCleanupDecision(true,true));
        cleanup.cleanSources();
        verify(storage,never()).headObject(any(HeadObjectRequest.class));
        verify(tasks,never()).sourceCleanupDecision("bucket","uploads/tasks/7/new.mp4");
    }

    @Test void replacesAreNotDeletedUsingOldListing() {
        when(storage.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(ListObjectsV2Response.builder().contents(object(key,"old",60)).build());
        when(tasks.sourceCleanupDecision("bucket",key)).thenReturn(new VideoUploadTaskMapper.SourceCleanupDecision(true,false));
        when(storage.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().eTag("new").build());
        cleanup.cleanSources();
        verify(storage,never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test void lateUploadIsFoundAgainWithoutPermanentCleanedFlag() {
        when(storage.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(
                ListObjectsV2Response.builder().contents(object(key,"first",60)).build(),
                ListObjectsV2Response.builder().contents(object(key,"late",30)).build());
        when(tasks.sourceCleanupDecision("bucket",key)).thenReturn(new VideoUploadTaskMapper.SourceCleanupDecision(true,false));
        when(storage.headObject(any(HeadObjectRequest.class))).thenReturn(
                HeadObjectResponse.builder().eTag("first").build(),HeadObjectResponse.builder().eTag("late").build());
        cleanup.cleanSources(); cleanup.cleanSources();
        var deletes=org.mockito.ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(storage,times(2)).deleteObject(deletes.capture());
        assertEquals("first",deletes.getAllValues().get(0).ifMatch());
        assertEquals("late",deletes.getAllValues().get(1).ifMatch());
    }

    @Test void orphanWaits48HoursAndPaginationContinues() {
        when(storage.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(
                ListObjectsV2Response.builder().contents(object(key,"old",49*60)).isTruncated(true).nextContinuationToken("next").build(),
                ListObjectsV2Response.builder().contents(object(key,"recent",24*60)).isTruncated(false).build());
        when(tasks.sourceCleanupDecision("bucket",key)).thenReturn(new VideoUploadTaskMapper.SourceCleanupDecision(null,false));
        when(storage.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().eTag("old").build());
        cleanup.cleanSources(); cleanup.cleanSources();
        verify(storage,times(1)).deleteObject(any(DeleteObjectRequest.class));
        var requests=org.mockito.ArgumentCaptor.forClass(ListObjectsV2Request.class);
        verify(storage,times(2)).listObjectsV2(requests.capture());
        assertEquals("next",requests.getAllValues().get(1).continuationToken());
    }
}
