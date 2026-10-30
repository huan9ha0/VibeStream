package com.vibestream.video.mq;

import com.vibestream.common.kafka.KafkaFailurePolicy;
import com.vibestream.video.service.VideoLikeConsumeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.event.ConsumerStoppedEvent;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class VideoLikeConsumer {
    private static final int MAX_RETRIES = 3;
    private static final Duration RETRY_DELAY = Duration.ofSeconds(5);
    private static final long BUDGET_NANOS = Duration.ofSeconds(30).toNanos();
    private static final long INCIDENT_INTERVAL_NANOS = Duration.ofSeconds(60).toNanos();

    private final DeadLetterPublishingRecoverer videoLikeDeadLetterRecoverer;
    private final VideoLikeConsumeService consumeService;
    private final KafkaFailurePolicy failurePolicy;

    // 监听和再均衡回调都在同一个消费线程；不同消费者不会共享失败状态。
    private final ThreadLocal<Map<TopicPartition, PartitionState>> states =
            ThreadLocal.withInitial(HashMap::new);

    private static final class PartitionState {
        long sequentialUntil = -1;
        long failedOffset = -1;
        int failures;
        RuntimeException pendingDlt;
        boolean dltPublished;
        final Incident business = new Incident();
        final Incident dlt = new Incident();

        void clearFailure() {
            failedOffset = -1;
            failures = 0;
            pendingDlt = null;
            dltPublished = false;
        }
    }

    private static final class Incident {
        long startedAt;
        long lastLogAt;
        long failures;

        void reset() {
            startedAt = 0;
            lastLogAt = 0;
            failures = 0;
        }
    }

    @KafkaListener(id = "videoLikeConsumer", idIsGroup = false,
            topics = "vibestream-video-like-commands-v1",
            containerFactory = "videoLikeKafkaListenerContainerFactory")
    public void consume(List<ConsumerRecord<String, VideoLikeCommand>> records,
                        Acknowledgment acknowledgment) {
        if (records.isEmpty()) {
            return;
        }
        long startedAt = System.nanoTime();
        boolean sequential = records.stream().anyMatch(record -> {
            var state = states.get().get(partitionOf(record));
            return state != null && state.sequentialUntil >= record.offset();
        });
        if (sequential) {
            consumeSequentially(records, acknowledgment, startedAt);
            return;
        }

        try {
            // 调用另一个 Bean，业务异常返回时整批数据库事务已回滚。
            consumeService.consumeBatch(records);
        } catch (RuntimeException failure) {
            var decision = failurePolicy.classify(failure);
            if (decision.action() == KafkaFailurePolicy.Action.RETRY_FOREVER) {
                records.stream().map(this::partitionOf).distinct().forEach(partition ->
                        report(partition, stateOf(partition).business,
                                "BUSINESS", decision.reason(), failure));
                acknowledgment.nack(0, RETRY_DELAY);
                return;
            }
            if (decision.action() == KafkaFailurePolicy.Action.RETRY_THEN_DLT) {
                consumeSequentially(records, acknowledgment, startedAt);
                return;
            }
            log.error("点赞批量消费停止，原因={}", decision.reason(), failure);
            throw failure;
        }

        // ACK 在业务 catch 外；提交失败不能误判为业务失败。
        acknowledgment.acknowledge();
        records.stream().map(this::partitionOf).distinct().forEach(partition -> {
            var state = states.get().get(partition);
            if (state != null) {
                recover(partition, state.business, "BUSINESS");
            }
        });
    }

    private void consumeSequentially(List<ConsumerRecord<String, VideoLikeCommand>> records,
                                     Acknowledgment acknowledgment, long startedAt) {
        // 先记录整批范围，nack 重投后继续逐条处理未提交的尾部。
        for (var record : records) {
            var state = stateOf(partitionOf(record));
            state.sequentialUntil = Math.max(state.sequentialUntil, record.offset());
        }
        for (int index = 0; index < records.size(); index++) {
            if (System.nanoTime() - startedAt >= BUDGET_NANOS) {
                acknowledgment.nack(index, Duration.ZERO);
                return;
            }
            var record = records.get(index);
            var partition = partitionOf(record);
            var state = stateOf(partition);
            if (state.failedOffset != record.offset()) {
                state.clearFailure();
                state.failedOffset = record.offset();
            }

            if (state.pendingDlt == null) {
                try {
                    consumeService.consumeBatch(List.of(record));
                } catch (RuntimeException failure) {
                    var decision = failurePolicy.classify(failure);
                    if (decision.action() == KafkaFailurePolicy.Action.RETRY_FOREVER) {
                        report(partition, state.business, "BUSINESS", decision.reason(), failure);
                        acknowledgment.nack(index, RETRY_DELAY);
                        return;
                    }
                    if (decision.action() == KafkaFailurePolicy.Action.STOP) {
                        log.error("点赞逐条消费停止，partition={}，offset={}，原因={}",
                                partition, record.offset(), decision.reason(), failure);
                        throw failure;
                    }
                    state.failures = Math.min(state.failures + 1, MAX_RETRIES + 1);
                    if (state.failures <= MAX_RETRIES) {
                        log.warn("点赞消息等待重试，partition={}，offset={}，次数={}/{}，原因={}",
                                partition, record.offset(), state.failures, MAX_RETRIES, decision.reason());
                        acknowledgment.nack(index, RETRY_DELAY);
                        return;
                    }
                    state.pendingDlt = failure;
                }
            }

            if (state.pendingDlt != null
                    && !publishDlt(record, partition, state, index, acknowledgment)) {
                return;
            }
            boolean businessSucceeded = state.pendingDlt == null;
            // 业务提交或 DLT 确认之后才提交 Kafka offset。
            acknowledgment.acknowledge(index);
            state.clearFailure();
            if (businessSucceeded) {
                recover(partition, state.business, "BUSINESS");
            } else {
                // 进入死信不代表业务故障恢复。
                state.business.reset();
            }
            if (state.sequentialUntil <= record.offset()) {
                state.sequentialUntil = -1;
            }
        }
    }

    private boolean publishDlt(ConsumerRecord<String, VideoLikeCommand> record,
                               TopicPartition partition, PartitionState state,
                               int index, Acknowledgment acknowledgment) {
        if (state.dltPublished) {
            return true;
        }
        try {
            // recoverer 等待 Broker 确认；失败时保留原业务异常。
            videoLikeDeadLetterRecoverer.accept(record, state.pendingDlt);
        } catch (RuntimeException failure) {
            var decision = failurePolicy.classifyDltFailure(failure);
            if (decision.action() == KafkaFailurePolicy.Action.RETRY_FOREVER) {
                report(partition, state.dlt, "DLT", decision.reason(), failure);
                acknowledgment.nack(index, RETRY_DELAY);
                return false;
            }
            log.error("点赞死信发送停止，partition={}，offset={}，原因={}",
                    partition, record.offset(), decision.reason(), failure);
            throw failure;
        }
        state.dltPublished = true;
        recover(partition, state.dlt, "DLT");
        log.error("点赞消息已进入死信，请排查并从原分区按序重放，partition={}，offset={}",
                partition, record.offset(), state.pendingDlt);
        return true;
    }

    private TopicPartition partitionOf(ConsumerRecord<String, VideoLikeCommand> record) {
        return new TopicPartition(record.topic(), record.partition());
    }

    private PartitionState stateOf(TopicPartition partition) {
        return states.get().computeIfAbsent(partition, ignored -> new PartitionState());
    }

    private void report(TopicPartition partition, Incident incident, String stage,
                        String reason, RuntimeException failure) {
        long now = System.nanoTime();
        if (incident.failures++ == 0) {
            incident.startedAt = now;
            incident.lastLogAt = now;
            log.error("点赞消费故障，partition={}，阶段={}，原因={}",
                    partition, stage, reason, failure);
        } else if (now - incident.lastLogAt >= INCIDENT_INTERVAL_NANOS) {
            incident.lastLogAt = now;
            log.error("点赞消费故障持续，partition={}，阶段={}，次数={}，持续秒数={}，原因={}",
                    partition, stage, incident.failures,
                    Duration.ofNanos(now - incident.startedAt).toSeconds(), reason, failure);
        }
    }

    private void recover(TopicPartition partition, Incident incident, String stage) {
        if (incident.failures > 0) {
            log.info("点赞消费故障恢复，partition={}，阶段={}，次数={}，持续秒数={}",
                    partition, stage, incident.failures,
                    Duration.ofNanos(System.nanoTime() - incident.startedAt).toSeconds());
            incident.reset();
        }
    }

    public void assignPartitions(Collection<TopicPartition> partitions) {
        // 协作再均衡可能保留原分区，只为新分配的分区建状态。
        partitions.forEach(this::stateOf);
    }

    public void clearPartitions(Collection<TopicPartition> partitions) {
        partitions.forEach(states.get()::remove);
    }

    @EventListener
    public void onConsumerStopped(ConsumerStoppedEvent event) {
        // Spring 默认同步派发该事件，当前线程即停止的消费线程；不要异步化此清理事件。
        states.remove();
    }
}
