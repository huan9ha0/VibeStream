package com.vibestream.media.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;

/**
 * 启动时确保目标 bucket 存在。
 *
 * <p>默认关闭：生产环境由基础设施创建 bucket，应用不该有建桶权限。
 * 本地/压测环境把 storage.ensure-bucket 设为 true，省去额外初始化脚本。
 */
@Slf4j
@Configuration
public class StorageBootstrap {

    @Bean
    ApplicationRunner ensureBucket(S3Client storage,
                                   @Value("${storage.bucket:vibestream-media}") String bucket,
                                   @Value("${storage.ensure-bucket:false}") boolean enabled) {
        return args -> {
            if (!enabled) {
                return;
            }
            try {
                storage.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
                log.info("对象存储 bucket 已存在：{}", bucket);
            } catch (RuntimeException missing) {
                try {
                    storage.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
                    log.info("已创建对象存储 bucket：{}", bucket);
                } catch (BucketAlreadyExistsException | BucketAlreadyOwnedByYouException exists) {
                    log.info("对象存储 bucket 已由其他实例创建：{}", bucket);
                }
            }
        };
    }
}
