package com.vibestream.media;

import com.vibestream.media.mapper.VideoUploadTaskMapper;
import com.vibestream.media.service.MultipartUploadService;
import com.vibestream.user.mapper.AppUserMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.*;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="RUN_LOCAL_S3", matches="true")
class MultipartUploadIT {
    @Test void resumeSignedPartsMergeAndCompareActualFile() throws Exception {
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create(
                System.getenv("RUSTFS_ACCESS_KEY"),System.getenv("RUSTFS_SECRET_KEY")));
        var configuration = S3Configuration.builder().pathStyleAccessEnabled(true).checksumValidationEnabled(false).build();
        try (var storage = S3Client.builder().endpointOverride(URI.create("http://localhost:9000"))
                .region(Region.US_EAST_1).credentialsProvider(credentials).serviceConfiguration(configuration).build();
             var signer = S3Presigner.builder().endpointOverride(URI.create("http://localhost:9000"))
                .region(Region.US_EAST_1).credentialsProvider(credentials).serviceConfiguration(configuration).build()) {
            byte[] file = Files.readAllBytes(Path.of(System.getProperty("user.home"),"Desktop","test001.mp4"));
            String key = "uploads/tasks/7/it-" + UUID.randomUUID() + ".mp4";
            String uploadId = storage.createMultipartUpload(r -> r.bucket("vibestream-media").key(key)
                    .contentType("video/mp4").metadata(Map.of("vibestream-task-id","42"))).uploadId();
            var task = new VideoUploadTaskMapper.Task();
            task.setId(42L); task.setUserId(7L); task.setExpectedSize((long) file.length);
            task.setBucket("vibestream-media"); task.setObjectKey(key); task.setStatus("UPLOADING");
            task.setUploadMode("MULTIPART"); task.setMultipartUploadId(uploadId); task.setPartSizeBytes(8*1024*1024);
            task.setFresh(true); task.setExpiresAt(LocalDateTime.now(ZoneOffset.UTC).plusHours(1));
            var tasks = mock(VideoUploadTaskMapper.class);
            var users = mock(AppUserMapper.class, RETURNS_DEEP_STUBS);
            when(users.findProfileById(7L).getStatus()).thenReturn(0);
            when(tasks.findOwned(7L,42L)).thenReturn(task);
            when(tasks.markMultipartComplete(eq(7L),eq(42L),anyString())).thenAnswer(call -> {
                task.setSourceEtag(call.getArgument(2)); return 1;
            });
            var service = new MultipartUploadService(tasks,users,storage,signer);
            try (var http = HttpClient.newHttpClient()) {
                try {
                    var tags = new ArrayList<MultipartUploadService.PartTag>();
                    var first = service.sign(7,42,new MultipartUploadService.SignRequest(List.of(1,2)));
                    for (var part : first.items()) tags.add(put(http,part,file,task.getPartSizeBytes()));
                    // 丢弃客户端实例后重新查询，只补传尚未完成的第三片。
                    service = new MultipartUploadService(tasks,users,storage,signer);
                    var progress = service.parts(7,42);
                    assertFalse(progress.completed()); assertEquals(2,progress.parts().size());
                    assertTrue(storage.listMultipartUploads(r -> r.bucket(task.getBucket()).prefix(key).maxUploads(100))
                            .uploads().stream().anyMatch(upload -> uploadId.equals(upload.uploadId()) && upload.initiated()!=null));
                    var last = service.sign(7,42,new MultipartUploadService.SignRequest(List.of(3))).items().getFirst();
                    tags.add(put(http,last,file,task.getPartSizeBytes()));
                    service.complete(7,42,new MultipartUploadService.CompleteRequest(tags));
                    assertTrue(service.parts(7,42).completed());
                    service.complete(7,42,new MultipartUploadService.CompleteRequest(List.of()));
                    byte[] merged = storage.getObjectAsBytes(r -> r.bucket(task.getBucket()).key(key)).asByteArray();
                    assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(file),
                            MessageDigest.getInstance("SHA-256").digest(merged));
                    System.out.println("Multipart resume verified: totalBytes="+file.length+", resumeBytes="
                            +(file.length-2L*task.getPartSizeBytes())+", sha256Match=true");
                } finally {
                    storage.deleteObject(r -> r.bucket(task.getBucket()).key(key));
                    try { storage.abortMultipartUpload(r -> r.bucket(task.getBucket()).key(key).uploadId(uploadId)); }
                    catch (S3Exception e) { if(e.statusCode()!=404) throw e; }
                }
            }
        }
    }

    private MultipartUploadService.PartTag put(HttpClient http, MultipartUploadService.PartUrl part,
                                               byte[] file,int size) throws Exception {
        int from = (part.partNumber()-1)*size;
        var request = HttpRequest.newBuilder(URI.create(part.url()));
        part.headers().forEach(request::header);
        var response = http.send(request.PUT(HttpRequest.BodyPublishers.ofByteArray(file,from,
                Math.min(size,file.length-from))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200,response.statusCode());
        return new MultipartUploadService.PartTag(part.partNumber(),response.headers().firstValue("ETag").orElseThrow());
    }
}
