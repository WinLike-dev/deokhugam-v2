package com.sprint.deokhugam.common.outbox;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// outbox-kafka 모드: 비즈니스 트랜잭션 안에서 아웃박스에 적재하고 릴레이가 Kafka로 보낸다
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
public class OutboxDomainEventPublisher implements DomainEventPublisher {

  private final OutboxEventPublisher outboxEventPublisher;

  @Override
  public void publish(
      String topic,
      String partitionKey,
      String eventType,
      String aggregateType,
      String aggregateId,
      Object payload) {
    outboxEventPublisher.publish(
        topic, partitionKey, eventType, aggregateType, aggregateId, payload);
  }
}
