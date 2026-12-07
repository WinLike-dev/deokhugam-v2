package com.sprint.deokhugam.common.outbox;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;

// 아웃박스 릴레이가 붙인 헤더를 읽는다
public final class EventHeaders {

  public static UUID eventId(ConsumerRecord<?, ?> record) {
    return UUID.fromString(require(record, OutboxPollingRelay.HEADER_EVENT_ID));
  }

  public static String eventType(ConsumerRecord<?, ?> record) {
    return require(record, OutboxPollingRelay.HEADER_EVENT_TYPE);
  }

  private static String require(ConsumerRecord<?, ?> record, String name) {
    String value = read(record, name);
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("이벤트 헤더 누락: " + name);
    }
    return value;
  }

  static String read(ConsumerRecord<?, ?> record, String name) {
    Header header = record.headers().lastHeader(name);
    return header == null || header.value() == null
        ? null
        : new String(header.value(), StandardCharsets.UTF_8);
  }

  private EventHeaders() {}
}
