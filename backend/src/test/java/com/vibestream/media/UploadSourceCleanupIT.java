package com.vibestream.media;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.*;
import software.amazon.awssdk.services.s3.model.*;
import java.net.URI;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_LOCAL_S3", matches="true")
class UploadSourceCleanupIT {
    @Test void conditionalDeletePreservesChangedObject() {
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create(
                System.getenv("RUSTFS_ACCESS_KEY"),System.getenv("RUSTFS_SECRET_KEY")));
        try (var storage = S3Client.builder().endpointOverride(URI.create("http://localhost:9000"))
                .region(Region.US_EAST_1).credentialsProvider(credentials)
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build()).build()) {
            String key="uploads/tasks/cleanup-it-"+UUID.randomUUID()+".mp4";
            try {
                String old=storage.putObject(r -> r.bucket("vibestream-media").key(key),RequestBody.fromString("old")).eTag();
                String current=storage.putObject(r -> r.bucket("vibestream-media").key(key),RequestBody.fromString("new")).eTag();
                var mismatch=assertThrows(S3Exception.class,() -> storage.deleteObject(r -> r.bucket("vibestream-media").key(key).ifMatch(old)));
                assertEquals(412,mismatch.statusCode());
                assertEquals("new",storage.getObjectAsBytes(r -> r.bucket("vibestream-media").key(key)).asUtf8String());
                storage.deleteObject(r -> r.bucket("vibestream-media").key(key).ifMatch(current));
                assertEquals(404,assertThrows(S3Exception.class,() -> storage.headObject(r -> r.bucket("vibestream-media").key(key))).statusCode());
                System.out.println("Conditional source delete verified: old ETag rejected, current ETag deleted");
            } finally { storage.deleteObject(r -> r.bucket("vibestream-media").key(key)); }
        }
    }
}
