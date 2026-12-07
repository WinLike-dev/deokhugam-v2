package com.sprint.deokhugam.common.outbox;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

// in-process 모드에서는 스프링 이벤트로 전달한다.
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.events", name = "delivery-mode", havingValue = "in-process")
public class InProcessDomainEventPublisher implements DomainEventPublisher {

  private final ApplicationEventPublisher events;

  @Override
  public void publish(
      String topic,
      String partitionKey,
      String eventType,
      String aggregateType,
      String aggregateId,
      Object payload) {
    events.publishEvent(payload);
  }
}
