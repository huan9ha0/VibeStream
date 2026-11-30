package com.vibestream.common.metrics;

import com.vibestream.comment.service.CommentException;
import com.vibestream.video.mq.VideoLikeCommand;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.TimeUnit;

/** No user/video/operation labels: metric cardinality stays bounded under load. */
@Aspect
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 1) // Outside transaction interceptor: observe successful COMMIT.
@RequiredArgsConstructor
public class PipelineMetrics {
    private final MeterRegistry registry;

    @Around("execution(* com.vibestream.comment.cache.HotCommentCacheStore.get(..))")
    public Object cacheRead(ProceedingJoinPoint call) throws Throwable {
        Object value = call.proceed();
        registry.counter("vibestream.comments.cache.reads", "result", value == null ? "miss" : "hit").increment();
        return value;
    }

    @Around("execution(* com.vibestream.comment.cache.HotCommentLoader.load(..))")
    public Object databaseLoad(ProceedingJoinPoint call) throws Throwable {
        return timed(call, "vibestream.comments.database.load");
    }

    @Around("execution(* com.vibestream.comment.cache.HotCommentCacheService.get(..))")
    public Object comments(ProceedingJoinPoint call) throws Throwable {
        return timed(call, "vibestream.comments.requests");
    }

    private Object timed(ProceedingJoinPoint call, String name) throws Throwable {
        Timer.Sample sample = Timer.start(registry);
        String result = "success";
        try { return call.proceed(); }
        catch (CommentException e) { result = e.code(); throw e; }
        catch (Throwable e) { result = "error"; throw e; }
        finally { sample.stop(registry.timer(name, "result", result)); }
    }

    @Around("execution(* com.vibestream.video.service.VideoLikeConsumeService.consumeBatch(..))")
    @SuppressWarnings("unchecked")
    public Object consume(ProceedingJoinPoint call) throws Throwable {
        Timer.Sample sample = Timer.start(registry);
        String result = "committed";
        try {
            Object value = call.proceed();
            var records = (List<ConsumerRecord<String, VideoLikeCommand>>) call.getArgs()[0];
            registry.counter("vibestream.likes.consumer.records", "result", "committed").increment(records.size());
            long now = System.currentTimeMillis();
            // Kafka record creation -> DB commit, includes queueing. Redeliveries are observations too.
            for (var record : records) {
                if (record.timestamp() > 0) registry.timer("vibestream.likes.commit.latency")
                        .record(Math.max(0, now - record.timestamp()), TimeUnit.MILLISECONDS);
            }
            return value;
        } catch (Throwable e) {
            result = "failed";
            registry.counter("vibestream.likes.consumer.failures").increment();
            throw e;
        } finally { sample.stop(registry.timer("vibestream.likes.batch", "result", result)); }
    }
}
