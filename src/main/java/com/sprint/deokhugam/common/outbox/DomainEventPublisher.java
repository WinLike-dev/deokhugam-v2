package com.sprint.deokhugam.common.outbox;

// 도메인이 이벤트를 내보내는 통로. 전달 모드에 따라 아웃박스에 적재하거나 스프링 이벤트로 발행한다
public interface DomainEventPublisher {

  void publish(
      String topic,
      String partitionKey,
      String eventType,
      String aggregateType,
      String aggregateId,
      Object payload);
}
