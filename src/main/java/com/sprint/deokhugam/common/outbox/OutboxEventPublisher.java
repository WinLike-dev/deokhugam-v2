package com.sprint.deokhugam.common.outbox;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

// 비즈니스 트랜잭션 안에서만 호출한다(MANDATORY). 원본이 롤백되면 아웃박스 행도 함께 사라진다
@Component
@RequiredArgsConstructor
public class OutboxEventPublisher {

  private final NamedParameterJdbcTemplate jdbc;
  private final ObjectMapper mapper;

  @Transactional(propagation = Propagation.MANDATORY)
  public UUID publish(
      String topic,
      String partitionKey,
      String eventType,
      String aggregateType,
      String aggregateId,
      Object payload) {
    UUID eventId = UUID.randomUUID();
    DomainEventEnvelope envelope =
        new DomainEventEnvelope(
            eventId, eventType, Instant.now(), aggregateType, aggregateId, payload);

    jdbc.update(
        """
        insert into outbox_events
            (id, event_id, aggregate_type, aggregate_id, event_type, topic, partition_key,
             payload, status, attempt_count, next_attempt_at, created_at)
        values
            (:id, :eventId, :aggregateType, :aggregateId, :eventType, :topic, :partitionKey,
             :payload, 'PENDING', 0, statement_timestamp(), statement_timestamp())
        """,
        Map.of(
            "id", UUID.randomUUID(),
            "eventId", eventId,
            "aggregateType", aggregateType,
            "aggregateId", aggregateId,
            "eventType", eventType,
            "topic", topic,
            "partitionKey", partitionKey,
            "payload", mapper.writeValueAsString(envelope)));
    return eventId;
  }
}
