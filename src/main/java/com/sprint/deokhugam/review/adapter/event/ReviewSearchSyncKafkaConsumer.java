package com.sprint.deokhugam.review.adapter.event;

import com.sprint.deokhugam.common.outbox.ConsumerGroups;
import com.sprint.deokhugam.common.outbox.EventHeaders;
import com.sprint.deokhugam.common.outbox.EventTopics;
import com.sprint.deokhugam.common.outbox.IdempotentEventExecutor;
import com.sprint.deokhugam.review.application.ReviewSearchSyncService;
import com.sprint.deokhugam.review.domain.ReviewEvent;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

// 리뷰 이벤트를 ES에 반영한다. ES가 실패하면 Kafka 재시도·DLT가 이어서 처리한다
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
@ConditionalOnProperty(prefix = "app.search", name = "engine", havingValue = "elasticsearch")
public class ReviewSearchSyncKafkaConsumer {

  private final IdempotentEventExecutor executor;
  private final ReviewSearchSyncService service;
  private final ObjectMapper mapper;

  @KafkaListener(topics = EventTopics.REVIEW, groupId = ConsumerGroups.ES_REVIEW_SYNC)
  public void consume(ConsumerRecord<String, String> record) {
    UUID eventId = EventHeaders.eventId(record);
    executor.execute(
        ConsumerGroups.ES_REVIEW_SYNC, eventId, () -> service.sync(parse(record.value())));
  }

  private ReviewEvent parse(String value) {
    return mapper.treeToValue(mapper.readTree(value).path("payload"), ReviewEvent.class);
  }
}
