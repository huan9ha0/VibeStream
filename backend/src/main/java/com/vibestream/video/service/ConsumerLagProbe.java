package com.vibestream.video.service;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * 采样点赞消费组的积压与消费速率。
 *
 * <p>速率用「已提交位点总量的增量 ÷ 时间」计算，比读自有指标更直接，
 * 也不依赖指标是否被外部抓取。
 */
@Slf4j
@Component
public class ConsumerLagProbe implements ConsumerLagSource {

    private final AdminClient admin;
    private final String groupId;

    private long lastCommittedTotal = -1;
    private long lastSampleNanos = 0;

    public ConsumerLagProbe(
            KafkaProperties kafkaProperties,
            @Value("${spring.kafka.consumer.group-id}") String groupId) {
        this.groupId = groupId;
        this.admin = AdminClient.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
                String.join(",", kafkaProperties.getBootstrapServers()),
                AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000,
                AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 6000));
    }

    @Override
    public Sample sample() {
        try {
            Map<TopicPartition, OffsetAndMetadata> committed =
                    admin.listConsumerGroupOffsets(groupId)
                            .partitionsToOffsetAndMetadata()
                            .get(6, java.util.concurrent.TimeUnit.SECONDS);
            if (committed.isEmpty()) {
                return new Sample(0, 0);
            }

            Map<TopicPartition, OffsetSpec> latest = new HashMap<>();
            committed.keySet().forEach(tp -> latest.put(tp, OffsetSpec.latest()));
            var end = admin.listOffsets(latest).all().get(6, java.util.concurrent.TimeUnit.SECONDS);

            long totalCommitted = 0;
            long lag = 0;
            for (var entry : committed.entrySet()) {
                long offset = entry.getValue().offset();
                long endOffset = end.get(entry.getKey()).offset();
                if (offset < 0) {
                    lag += endOffset;         // 尚未提交过，整段都算积压
                } else {
                    totalCommitted += offset;
                    lag += Math.max(0, endOffset - offset);
                }
            }

            long now = System.nanoTime();
            double rate = 0;
            if (lastCommittedTotal >= 0 && lastSampleNanos > 0) {
                long delta = totalCommitted - lastCommittedTotal;
                double seconds = (now - lastSampleNanos) / 1_000_000_000.0;
                // 位点回退（再均衡回拨）时不产生负速率。
                if (delta > 0 && seconds > 0) {
                    rate = delta / seconds;
                }
            }
            lastCommittedTotal = totalCommitted;
            lastSampleNanos = now;
            return new Sample(lag, rate);
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("读取点赞消费组积压失败", failure);
            // 读不到就当作「未知」：返回 -1 让调用方保持现状，避免误开闸或误关闸。
            return new Sample(-1, 0);
        }
    }

    @PreDestroy
    void close() {
        admin.close(Duration.ofSeconds(2));
    }
}
