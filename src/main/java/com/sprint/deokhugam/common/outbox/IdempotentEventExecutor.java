package com.sprint.deokhugam.common.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// 같은 (eventId, consumerGroup)는 한 번만 처리한다. 핸들러가 던지면 삽입도 함께 롤백돼 재시도가 살아난다
@Component
@RequiredArgsConstructor
public class IdempotentEventExecutor {

  static final String DUPLICATE = "deokhugam.kafka.idempotency.duplicate";

  private final NamedParameterJdbcTemplate jdbc;
  private final MeterRegistry registry;

  @Transactional
  public void execute(String consumerGroup, UUID eventId, Runnable handler) {
    int inserted =
        jdbc.update(
            """
            insert into processed_events (event_id, consumer_group, processed_at)
            values (:eventId, :group, statement_timestamp())
            on conflict (event_id, consumer_group) do nothing
            """,
            Map.of("eventId", eventId, "group", consumerGroup));
    if (inserted == 0) {
      Counter.builder(DUPLICATE).tag("group", consumerGroup).register(registry).increment();
      return;
    }
    handler.run();
  }
}
