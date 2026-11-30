package com.vibestream.common.config;

import com.vibestream.video.mq.VideoLikeCommand;
import com.vibestream.video.mq.VideoLikeConsumer;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.kafka.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.*;

import java.time.Duration;
import java.util.Collection;

@Configuration
public class KafkaConsumerConfig {
    @Bean
    public ConcurrentKafkaListenerContainerFactory<Object, Object>
    videoLikeKafkaListenerContainerFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
            ConsumerFactory<Object, Object> consumerFactory,
            ObjectProvider<VideoLikeConsumer> listenerProvider
    ) {
        var factory = new ConcurrentKafkaListenerContainerFactory<Object, Object>();
        // 继承 application.yml 的 batch、手动 ACK、并发数等配置。
        configurer.configure(factory, consumerFactory);
        // 延迟取得监听器，避免工厂创建时与 @KafkaListener 的注册互相依赖。
        factory.getContainerProperties().setConsumerRebalanceListener(
                new ConsumerAwareRebalanceListener() {
                    @Override
                    public void onPartitionsRevokedBeforeCommit(
                            Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
                        listenerProvider.getObject().clearPartitions(partitions);
                    }

                    @Override
                    public void onPartitionsLost(
                            Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
                        // 分区已经丢失，不能执行父类可能触发的 offset 提交。
                        listenerProvider.getObject().clearPartitions(partitions);
                    }

                    @Override
                    public void onPartitionsAssigned(
                            Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
                        listenerProvider.getObject().assignPartitions(partitions);
                    }
                });
        return factory;
    }

    //CommonErrorHandler：Spring Kafka 提供的一个接口，统一处理 Kafka 消费过程中发生的异常
    @Bean
    public CommonErrorHandler kafkaErrorHandler() {
        return new CommonContainerStoppingErrorHandler();
        //CommonContainerStoppingErrorHandler是 Spring Kafka 提供的一个 CommonErrorHandler 实现类。
        //发生消费异常时，停止当前 Kafka Listener 容器。
    }
    @Bean//死信发送器
    public DeadLetterPublishingRecoverer videoLikeDeadLetterRecoverer(
            KafkaTemplate<String, VideoLikeCommand> kafkaTemplate
    ) {
        var recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, exception) -> new TopicPartition(
                        "vibestream-video-like-commands-v1.DLT",
                        record.partition()
                )
        );

        // 死信发送失败或确认超时，必须抛出异常。
        recoverer.setFailIfSendResultIsError(true);
        // DLT 必须有相同分区，不能静默改投其他分区破坏顺序。
        recoverer.setVerifyPartition(false);
        recoverer.setThrowIfNoDestinationReturned(true);
        //配置等待发送结果的时间参数为 15 秒。实际等待上限还会参考 Kafka 生产者的投递超时配置，并非整个处理流程固定最多 15 秒。
        recoverer.setWaitForSendResultTimeout(Duration.ofSeconds(15));

        return recoverer;
    }
}
