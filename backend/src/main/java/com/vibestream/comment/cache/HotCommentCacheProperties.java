package com.vibestream.comment.cache;

import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

@Data
@Component
@Validated
@ConfigurationProperties(prefix = "vibestream.cache.hot-comments")
public class HotCommentCacheProperties {

    private boolean enabled = true;

    @Min(1)
    private long ttlSeconds = 20;

    @Min(0)
    private long jitterSeconds = 10;

    @Min(1)
    private long emptyTtlSeconds = 5;

    @Min(1)
    private long notFoundTtlSeconds = 5;

    @Min(1)
    private int maxConcurrentLoads = 8;

    @Min(1)
    private long localCacheTtlSeconds = 5;

    @Min(1)
    private int localCacheMaxEntries = 200;

    @Min(1)
    private long redisCooldownMillis = 5_000;

    @Min(1)
    private long fallbackWaitMillis = 300;
}
