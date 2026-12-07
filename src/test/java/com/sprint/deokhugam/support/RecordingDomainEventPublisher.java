package com.sprint.deokhugam.support;

import com.sprint.deokhugam.common.outbox.DomainEventPublisher;
import java.util.ArrayList;
import java.util.List;

// 단위 테스트에서 발행된 이벤트 payload만 모은다. 토픽·키는 필요할 때만 본다
public class RecordingDomainEventPublisher implements DomainEventPublisher {

  private final List<Object> payloads = new ArrayList<>();
  private final List<String> topics = new ArrayList<>();

  @Override
  public void publish(
      String topic,
      String partitionKey,
      String eventType,
      String aggregateType,
      String aggregateId,
      Object payload) {
    topics.add(topic);
    payloads.add(payload);
  }

  public List<Object> payloads() {
    return payloads;
  }

  public List<String> topics() {
    return topics;
  }
}
