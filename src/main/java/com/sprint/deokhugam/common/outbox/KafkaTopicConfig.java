package com.sprint.deokhugam.common.outbox;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

// 로컬 단일 브로커를 기준으로 토픽 복제 수를 1로 둔다.
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.events", name = "delivery-mode", havingValue = "outbox-kafka")
public class KafkaTopicConfig {

  @Bean
  public NewTopic bookEventsTopic() {
    return topic(EventTopics.BOOK);
  }

  @Bean
  public NewTopic reviewEventsTopic() {
    return topic(EventTopics.REVIEW);
  }

  @Bean
  public NewTopic notificationEventsTopic() {
    return topic(EventTopics.NOTIFICATION);
  }

  @Bean
  public NewTopic userActivityEventsTopic() {
    return topic(EventTopics.USER_ACTIVITY);
  }

  @Bean
  public NewTopic storageEventsTopic() {
    return topic(EventTopics.STORAGE);
  }

  private NewTopic topic(String name) {
    return TopicBuilder.name(name).partitions(3).replicas(1).build();
  }
}
