package com.sprint.deokhugam.common.outbox;

import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;

// 멱등 소비와 재시도·DLQ를 켠다. 재시도 2번(총 3회) 뒤에도 실패하면 .DLT로 보낸다
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
public class KafkaConsumerConfig {

  @Bean
  public NewTopic bookDltTopic() {
    return dlt(EventTopics.BOOK);
  }

  @Bean
  public NewTopic reviewDltTopic() {
    return dlt(EventTopics.REVIEW);
  }

  @Bean
  public NewTopic notificationDltTopic() {
    return dlt(EventTopics.NOTIFICATION);
  }

  @Bean
  public NewTopic userActivityDltTopic() {
    return dlt(EventTopics.USER_ACTIVITY);
  }

  @Bean
  public NewTopic storageDltTopic() {
    return dlt(EventTopics.STORAGE);
  }

  @Bean
  public DeadLetterPublishingRecoverer deadLetterPublishingRecoverer(
      KafkaOperations<?, ?> kafkaTemplate, DeadLetterEventStore store, MeterRegistry registry) {
    DlqRecordingPublishingRecoverer recoverer =
        new DlqRecordingPublishingRecoverer(kafkaTemplate, store, registry);
    // 원본과 같은 파티션 번호로 보낸다. .DLT 파티션 수를 원본과 같게 둔 이유
    recoverer.setVerifyPartition(true);
    return recoverer;
  }

  @Bean
  public DefaultErrorHandler kafkaErrorHandler(DeadLetterPublishingRecoverer recoverer) {
    DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, new FixedBackOff(500L, 2L));
    // 역직렬화·형식 오류는 다시 시도해도 같으니 바로 .DLT로 보낸다
    handler.addNotRetryableExceptions(IllegalArgumentException.class, JacksonException.class);
    return handler;
  }

  private static NewTopic dlt(String topic) {
    return TopicBuilder.name(EventTopics.dlt(topic)).partitions(3).replicas(1).build();
  }
}
