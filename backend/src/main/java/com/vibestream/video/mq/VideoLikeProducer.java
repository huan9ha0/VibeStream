package com.vibestream.video.mq;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;

@Component
public class VideoLikeProducer {

    private static final String TOPIC =
            "vibestream-video-like-commands-v1";

    private final KafkaTemplate<String, VideoLikeCommand> kafkaTemplate;

    public VideoLikeProducer(
            KafkaTemplate<String, VideoLikeCommand> kafkaTemplate
    ) {
        this.kafkaTemplate = kafkaTemplate;
    }

    public CompletableFuture<SendResult<String, VideoLikeCommand>> send(
            VideoLikeCommand command
    ) {
        String key = command.userId() + ":" + command.videoId();
        return kafkaTemplate.send(TOPIC, key, command);
    }
}
