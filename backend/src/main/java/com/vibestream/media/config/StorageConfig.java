package com.vibestream.media.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;

@Configuration
public class StorageConfig {

    @Bean(destroyMethod = "close")
    //destroyMethod = "close"	应用退出时关闭工具
    public S3Presigner s3Presigner(
            // 预签名 URL 会被浏览器直接访问，所以必须用"外部可达"的地址；
            // 服务端自己的 S3Client 仍用容器内地址，避免公网绕路。
            @Value("${storage.public-endpoint:${storage.endpoint}}") String endpoint,
            @Value("${storage.region}") String region,
            @Value("${storage.access-key}") String accessKey,
            @Value("${storage.secret-key}") String secretKey) {
        //创建一个"签名地址生成器"
        return S3Presigner.builder()
                //指定对象存储的访问地址，告诉 SDK 使用你的 RustFS 地址。URI.create() 把字符串转换为 URI 对象。
                .endpointOverride(URI.create(endpoint))
                //设置签名使用的区域，例如 us-east-1。
                //区域是 S3 签名计算需要的参数。即使 RustFS 部署在本机，也需要配置成服务端接受的值。
                .region(Region.of(region))
                // 让签名器使用这组凭证
                .credentialsProvider(
                        // 始终提供这组固定凭证
                        StaticCredentialsProvider.create(
                                // 凭证：访问密钥 ID + 秘密密钥
                                AwsBasicCredentials.create(accessKey, secretKey)
                        )
                )
                .serviceConfiguration(
                        S3Configuration.builder()
                                //让桶名放在 URL 路径里：
                                .pathStyleAccessEnabled(true)
                                .checksumValidationEnabled(false)
                                .build()
                )
                .build();
    }
}
