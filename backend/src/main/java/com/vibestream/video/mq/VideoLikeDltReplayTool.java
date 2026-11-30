package com.vibestream.video.mq;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.support.KafkaHeaders;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class VideoLikeDltReplayTool {
    private static final String ORIGINAL_TOPIC = "vibestream-video-like-commands-v1";
    private static final String DLT_TOPIC = ORIGINAL_TOPIC + ".DLT";
    private static final String BROKER = "localhost:9092";
    private static final ObjectMapper MAPPER = new ObjectMapper(
            new JsonFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION));

    public static void main(String[] args) {
        boolean replay;
        int index;
        if (args.length == 2) {
            replay = false;
            index = 0;
        } else if (args.length == 3 && ("preview".equals(args[0]) || "replay".equals(args[0]))) {
            replay = "replay".equals(args[0]);
            index = 1;
        } else {
            throw new IllegalArgumentException("用法：preview 分区 DLT-offset 或 replay 分区 DLT-offset；两个参数默认预览");
        }
        int partition = Integer.parseInt(args[index]);
        long offset = Long.parseLong(args[index + 1]);
        var record = readRecord(partition, offset);
        preview(record);
        if (replay) {
            int originalPartition = validateSource(record);
            String operationId = validateCommand(record);
            send(record, originalPartition, operationId);
        } else {
            System.out.println("当前为预览模式，没有发送消息。");
        }
    }

    private static void preview(ConsumerRecord<String, String> record) {
        System.out.println("死信位置：" + record.topic() + "-" + record.partition() + "@" + record.offset());
        System.out.println("消息 key：" + record.key());
        System.out.println("消息内容：" + record.value());
        System.out.println("原主题：" + showText(record.headers(), KafkaHeaders.DLT_ORIGINAL_TOPIC));
        System.out.println("原分区：" + showNumber(record.headers(), KafkaHeaders.DLT_ORIGINAL_PARTITION, 4));
        System.out.println("原 offset：" + showNumber(record.headers(), KafkaHeaders.DLT_ORIGINAL_OFFSET, 8));
        System.out.println("异常类型：" + showText(record.headers(), KafkaHeaders.DLT_EXCEPTION_FQCN));
        System.out.println("异常原因：" + showText(record.headers(), KafkaHeaders.DLT_EXCEPTION_MESSAGE));
    }

    private static ConsumerRecord<String, String> readRecord(int partition, long offset) {
        if (partition < 0 || offset < 0) {
            throw new IllegalArgumentException("分区和 offset 不能小于 0");
        }
        var props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BROKER);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none");
        props.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 1);
        props.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 10000);
        props.put(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);

        var target = new TopicPartition(DLT_TOPIC, partition);
        try (var consumer = new KafkaConsumer<String, String>(props)) {
            if (consumer.partitionsFor(DLT_TOPIC).stream().noneMatch(info -> info.partition() == partition)) {
                throw new IllegalArgumentException("DLT 分区不存在：" + partition);
            }
            consumer.assign(List.of(target));
            long beginning = consumer.beginningOffsets(List.of(target)).get(target);
            long end = consumer.endOffsets(List.of(target)).get(target);
            if (offset < beginning || offset >= end) {
                throw new IllegalArgumentException("DLT offset 超出可读范围 [" + beginning + ", " + end + ")");
            }
            consumer.seek(target, offset);
            long started = System.nanoTime();
            while (System.nanoTime() - started < Duration.ofSeconds(10).toNanos()) {
                for (var record : consumer.poll(Duration.ofMillis(500))) {
                    if (record.offset() != offset) {
                        throw new IllegalStateException("指定 offset 不存在，拒绝使用下一条消息");
                    }
                    return record;
                }
            }
            throw new IllegalStateException("等待超时，未读到指定消息");
        }
    }

    private static int validateSource(ConsumerRecord<String, String> record) {
        String topic = requiredText(record.headers(), KafkaHeaders.DLT_ORIGINAL_TOPIC);
        long partition = requiredNumber(record.headers(), KafkaHeaders.DLT_ORIGINAL_PARTITION, 4);
        long offset = requiredNumber(record.headers(), KafkaHeaders.DLT_ORIGINAL_OFFSET, 8);
        if (!ORIGINAL_TOPIC.equals(topic) || partition != record.partition() || offset < 0) {
            throw new IllegalArgumentException("DLT 来源主题、分区或 offset 不符合重放要求");
        }
        return (int) partition;
    }

    static String validateCommand(ConsumerRecord<String, String> record) {
        if (record.value() == null) {
            throw new IllegalArgumentException("消息内容为空");
        }
        JsonNode command;
        try (JsonParser parser = MAPPER.createParser(record.value())) {
            command = MAPPER.readTree(parser);
            if (parser.nextToken() != null) {
                throw new IllegalArgumentException("消息含有多余 JSON 内容");
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("消息不是有效 JSON，或存在重复字段", e);
        }
        if (command == null || !command.isObject()) {
            throw new IllegalArgumentException("消息必须是 JSON 对象");
        }
        JsonNode idNode = command.get("operationId");
        if (idNode == null || !idNode.isTextual()) {
            throw new IllegalArgumentException("operationId 必须是规范小写 UUID");
        }
        String operationId = idNode.textValue();
        try {
            if (!UUID.fromString(operationId).toString().equals(operationId)) {
                throw new IllegalArgumentException("operationId 必须是规范小写 UUID");
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("operationId 必须是规范小写 UUID", e);
        }
        long userId = positiveLong(command, "userId");
        long videoId = positiveLong(command, "videoId");
        positiveLong(command, "version");
        JsonNode liked = command.get("liked");
        if (liked == null || !liked.isBoolean()) {
            throw new IllegalArgumentException("liked 必须是布尔值");
        }
        if (!(userId + ":" + videoId).equals(record.key())) {
            throw new IllegalArgumentException("消息 key 与 userId:videoId 不一致");
        }
        return operationId;
    }

    private static long positiveLong(JsonNode command, String field) {
        JsonNode value = command.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new IllegalArgumentException(field + " 必须是 long 范围内的正整数");
        }
        return value.longValue();
    }

    private static void send(ConsumerRecord<String, String> record, int partition, String operationId) {
        var props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BROKER);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5000);
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10000);
        props.put(ProducerConfig.LINGER_MS_CONFIG, 5);
        try (var producer = new KafkaProducer<String, String>(props)) {
            if (producer.partitionsFor(ORIGINAL_TOPIC).stream().noneMatch(info -> info.partition() == partition)) {
                throw new IllegalArgumentException("原主题目标分区不存在：" + partition);
            }
            // 原 JSON 原样发送，不复制 DLT 异常头。
            var message = new ProducerRecord<>(ORIGINAL_TOPIC, partition, record.key(), record.value());
            try {
                var metadata = producer.send(message).get(15, TimeUnit.SECONDS);
                System.out.println("Broker 已确认重放：" + metadata.topic() + "-" + metadata.partition()
                        + "@" + metadata.offset() + "，operationId=" + operationId);
                System.out.println("业务处理结果仍需查询操作记录；原死信已保留。");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("发送被中断，结果可能未知；不要自动换 ID 重发", e);
            } catch (ExecutionException | TimeoutException | RuntimeException e) {
                throw new IllegalStateException("发送结果可能未知；按原 operationId 排查，不要自动换 ID 重发", e);
            }
        }
    }

    private static String showText(Headers headers, String name) {
        try {
            return requiredText(headers, name);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private static String showNumber(Headers headers, String name, int length) {
        try {
            return Long.toString(requiredNumber(headers, name, length));
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private static String requiredText(Headers headers, String name) {
        return new String(uniqueHeader(headers, name), StandardCharsets.UTF_8);
    }

    private static long requiredNumber(Headers headers, String name, int length) {
        byte[] value = uniqueHeader(headers, name);
        if (value.length != length) {
            throw new IllegalArgumentException(name + " 格式错误");
        }
        return length == 4 ? ByteBuffer.wrap(value).getInt() : ByteBuffer.wrap(value).getLong();
    }

    private static byte[] uniqueHeader(Headers headers, String name) {
        byte[] value = null;
        for (Header header : headers.headers(name)) {
            if (header.value() == null) {
                throw new IllegalArgumentException(name + " 格式错误");
            }
            if (value != null && !Arrays.equals(value, header.value())) {
                throw new IllegalArgumentException(name + " 重复且值冲突");
            }
            value = header.value();
        }
        if (value == null) {
            throw new IllegalArgumentException(name + " 缺失");
        }
        return value;
    }
}
