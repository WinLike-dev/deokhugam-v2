package com.sprint.deokhugam.book.adapter.event;

import com.sprint.deokhugam.book.application.required.ThumbnailStoragePort;
import com.sprint.deokhugam.book.domain.ThumbnailDeleteEvent;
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

// S3 삭제에 실패하면 Kafka에서 다시 시도한다.
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
public class StorageCleanupKafkaConsumer {

  private final IdempotentEventExecutor executor;
  private final ThumbnailStoragePort thumbnailStoragePort;
  private final ObjectMapper mapper;

  @KafkaListener(topics = EventTopics.STORAGE, groupId = ConsumerGroups.STORAGE)
  public void consume(ConsumerRecord<String, String> record) {
    UUID eventId = EventHeaders.eventId(record);
    executor.execute(ConsumerGroups.STORAGE, eventId, () -> handle(record.value()));
  }

  private void handle(String value) {
    ThumbnailDeleteEvent event =
        mapper.treeToValue(mapper.readTree(value).path("payload"), ThumbnailDeleteEvent.class);
    if (event.objectKey() != null) {
      thumbnailStoragePort.deleteOrThrow(event.objectKey());
    }
  }
}
