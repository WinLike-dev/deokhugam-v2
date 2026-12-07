package com.sprint.deokhugam.common.outbox;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// ADMIN이 .DLT에 쌓인 이벤트를 조회하고 원본 토픽으로 다시 넣는다
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
public class DeadLetterAdminService {

  static final String STATUS_FAILED = "FAILED";
  private final DeadLetterEventStore store;
  private final KafkaTemplate<String, String> kafkaTemplate;

  public List<DeadLetterEvent> list(String status, int limit) {
    return store.find(status, limit);
  }

  @Transactional
  public DeadLetterEvent replay(UUID id) {
    // 전송 확인까지 행 잠금을 유지하고 실패하면 변경을 롤백한다.
    DeadLetterEvent event = store.markReplayed(id).orElseThrow(() -> replayConflict(id));

    ProducerRecord<String, String> record =
        new ProducerRecord<>(event.originalTopic(), event.partitionKey(), event.payload());
    if (event.eventId() != null) {
      record.headers().add(OutboxPollingRelay.HEADER_EVENT_ID, bytes(event.eventId().toString()));
    }
    if (event.eventType() != null) {
      record.headers().add(OutboxPollingRelay.HEADER_EVENT_TYPE, bytes(event.eventType()));
    }
    kafkaTemplate.send(record).join();
    return event;
  }

  private BusinessException replayConflict(UUID id) {
    if (store.exists(id)) {
      return new BusinessException(CommonErrorCode.CONFLICT, "이미 재발행된 DLQ. id=" + id);
    }
    return new BusinessException(CommonErrorCode.NOT_FOUND, "dlqId=" + id);
  }

  private static byte[] bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }
}
