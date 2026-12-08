package com.sprint.deokhugam.book.adapter.event;

import com.sprint.deokhugam.book.application.BookSearchSyncService;
import com.sprint.deokhugam.book.domain.BookEvent;
import com.sprint.deokhugam.common.outbox.ConsumerGroups;
import com.sprint.deokhugam.common.outbox.EventHeaders;
import com.sprint.deokhugam.common.outbox.EventTopics;
import com.sprint.deokhugam.common.outbox.IdempotentEventExecutor;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

// 도서 이벤트를 ES에 반영한다. ES가 실패하면 Kafka 재시도·DLT가 이어서 처리한다
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
@ConditionalOnProperty(prefix = "app.search", name = "engine", havingValue = "elasticsearch")
public class BookSearchSyncKafkaConsumer {

  private final IdempotentEventExecutor executor;
  private final BookSearchSyncService service;
  private final ObjectMapper mapper;

  @KafkaListener(topics = EventTopics.BOOK, groupId = ConsumerGroups.ES_BOOK_SYNC)
  public void consume(ConsumerRecord<String, String> record) {
    UUID eventId = EventHeaders.eventId(record);
    executor.execute(
        ConsumerGroups.ES_BOOK_SYNC, eventId, () -> service.sync(parse(record.value())));
  }

  private BookEvent parse(String value) {
    return mapper.treeToValue(mapper.readTree(value).path("payload"), BookEvent.class);
  }
}
