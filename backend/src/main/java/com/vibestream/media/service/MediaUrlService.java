package com.vibestream.media.service;

import com.vibestream.media.exception.MediaSigningException;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.time.Duration;
import java.time.Instant;

@Service
public class MediaUrlService {

    private final S3Presigner presigner;

    public MediaUrlService(S3Presigner presigner) {
        this.presigner = presigner;
    }
    //把桶名和文件名，转换成临时访问地址。
    public SignedUrl createReadUrl(String bucket, String objectKey) {

        // 1. 指定要访问的文件
        GetObjectRequest objectRequest = GetObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .build();

        // 2. 设置链接有效期
        GetObjectPresignRequest presignRequest =
                GetObjectPresignRequest.builder()
                        .signatureDuration(Duration.ofMinutes(10))
                        .getObjectRequest(objectRequest)
                        .build();

        // 3. 本地计算签名，得到访问地址
        try {
            var result = presigner.presignGetObject(presignRequest);

            return new SignedUrl(
                    result.url().toExternalForm(),
                    result.expiration()
            );
        } catch (SdkException exception) {
            throw new MediaSigningException(exception);
        }
    }

    public record SignedUrl(String url, Instant expiresAt) {
    }
}
