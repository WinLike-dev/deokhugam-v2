package com.sprint.deokhugam.dashboard.book.adapter.event;

import com.sprint.deokhugam.book.domain.BookEvent;
import com.sprint.deokhugam.common.outbox.ConsumerGroups;
import com.sprint.deokhugam.common.outbox.EventHeaders;
import com.sprint.deokhugam.common.outbox.EventTopics;
import com.sprint.deokhugam.common.outbox.IdempotentEventExecutor;
import com.sprint.deokhugam.dashboard.book.application.provided.command.PopularBookCommand;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

// 중립 도서 이벤트를 듣고 인기 도서에서 지운다. 생성·수정·통계 이벤트는 인기 도서와 무관해 넘긴다
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
public class PopularBookKafkaConsumer {

  private final IdempotentEventExecutor executor;
  private final PopularBookCommand popularBookCommand;
  private final ObjectMapper mapper;

  @KafkaListener(topics = EventTopics.BOOK, groupId = ConsumerGroups.POPULAR_BOOK)
  public void consume(ConsumerRecord<String, String> record) {
    BookEvent event =
        mapper.treeToValue(mapper.readTree(record.value()).path("payload"), BookEvent.class);
    if (!event.deleted()) {
      return;
    }
    UUID eventId = EventHeaders.eventId(record);
    executor.execute(
        ConsumerGroups.POPULAR_BOOK,
        eventId,
        () -> popularBookCommand.deletePopularBook(event.bookId()));
  }
}
