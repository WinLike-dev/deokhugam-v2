package com.sprint.deokhugam.common.outbox;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.InterruptException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.kafka.core.KafkaProducerException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.events", name = "delivery-mode", havingValue = "outbox-kafka")
public class OutboxPollingRelay {

  static final String HEADER_EVENT_ID = "eventId";
  static final String HEADER_EVENT_TYPE = "eventType";
  static final String HEADER_AGGREGATE_TYPE = "aggregateType";
  static final String HEADER_AGGREGATE_ID = "aggregateId";

  private static final int MAX_BACKOFF_SECONDS = 60;
  private static final int MAX_ERROR_LENGTH = 1000;

  private final NamedParameterJdbcTemplate jdbc;
  private final KafkaTemplate<String, String> kafkaTemplate;
  private final TransactionTemplate transactionTemplate;
  private final OutboxProperties properties;
  private final OutboxMetrics metrics;

  public OutboxPollingRelay(
      NamedParameterJdbcTemplate jdbc,
      KafkaTemplate<String, String> kafkaTemplate,
      PlatformTransactionManager transactionManager,
      OutboxProperties properties,
      OutboxMetrics metrics) {
    this.jdbc = jdbc;
    this.kafkaTemplate = kafkaTemplate;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.properties = properties;
    this.metrics = metrics;
  }

  @Scheduled(fixedDelayString = "${app.outbox.poll-interval:500ms}")
  public void relay() {
    if (!properties.enabled()) {
      return;
    }
    try {
      relayBatch();
    } catch (RuntimeException e) {
      log.warn("아웃박스 릴레이 실패", e);
    }
  }

  public int relayBatch() {
    return relayBatch(properties.batchSize());
  }

  int relayBatch(int limit) {
    int processed = 0;
    while (processed < limit && !Thread.currentThread().isInterrupted()) {
      // Kafka 응답을 기다리는 동안 행 하나만 잠근다.
      OutboxMetrics.Result result = transactionTemplate.execute(status -> relayOne());
      if (result == null) {
        break;
      }
      metrics.record(result);
      processed++;
      if (result == OutboxMetrics.Result.FAIL) {
        break;
      }
    }
    return processed;
  }

  private OutboxMetrics.Result relayOne() {
    List<PendingEvent> events =
        jdbc.query(
            """
        select e.id, e.event_id, e.aggregate_type, e.aggregate_id, e.event_type, e.topic,
               e.partition_key, e.payload, e.attempt_count
        from outbox_events e
        where e.status = 'PENDING' and e.next_attempt_at <= statement_timestamp()
          and not exists (
            select 1 from outbox_events earlier
            where earlier.status = 'PENDING'
              and earlier.topic = e.topic and earlier.partition_key = e.partition_key
              and (earlier.created_at, earlier.id) < (e.created_at, e.id)
          )
        order by e.next_attempt_at, e.created_at, e.id
        limit 1
        for update of e skip locked
        """,
            Map.of(),
            ROW_MAPPER);
    if (events.isEmpty()) {
      return null;
    }

    PendingEvent event = events.getFirst();
    ProducerRecord<String, String> record =
        new ProducerRecord<>(event.topic(), event.partitionKey(), event.payload());
    record.headers().add(HEADER_EVENT_ID, bytes(event.eventId().toString()));
    record.headers().add(HEADER_EVENT_TYPE, bytes(event.eventType()));
    record.headers().add(HEADER_AGGREGATE_TYPE, bytes(event.aggregateType()));
    record.headers().add(HEADER_AGGREGATE_ID, bytes(event.aggregateId()));
    try {
      // 프로듀서가 결과를 확정할 때까지 행 잠금을 유지한다.
      kafkaTemplate.send(record).join();
    } catch (InterruptException e) {
      Thread.currentThread().interrupt();
      return null;
    } catch (CompletionException e) {
      return handleFailure(event, e.getCause());
    } catch (RuntimeException e) {
      return handleFailure(event, e);
    }
    markPublished(event.id());
    return OutboxMetrics.Result.SUCCESS;
  }

  private void markPublished(UUID id) {
    jdbc.update(
        """
        update outbox_events
        set status = 'PUBLISHED', published_at = statement_timestamp(), last_error = null
        where id = :id
        """,
        Map.of("id", id));
  }

  private OutboxMetrics.Result handleFailure(PendingEvent event, Throwable error) {
    int attempt =
        event.attemptCount() < Integer.MAX_VALUE ? event.attemptCount() + 1 : Integer.MAX_VALUE;
    if (error instanceof KafkaProducerException && error.getCause() != null) {
      error = error.getCause();
    }
    String message = truncate(error.getClass().getSimpleName() + ": " + error.getMessage());
    if (attempt >= properties.maxAttempts()) {
      jdbc.update(
          """
          update outbox_events
          set attempt_count = :attempt, status = 'FAILED', last_error = :error
          where id = :id
          """,
          Map.of("id", event.id(), "attempt", attempt, "error", message));
      log.error("아웃박스 발행 포기. eventId={}, attempts={}, error={}", event.eventId(), attempt, message);
      return OutboxMetrics.Result.DEAD;
    }

    // 지수 백오프: 1s, 2s, 4s ... 최대 60s
    long backoffSeconds = Math.min(MAX_BACKOFF_SECONDS, 1L << Math.min(attempt - 1, 6));
    jdbc.update(
        """
        update outbox_events
        set attempt_count = :attempt, last_error = :error,
            next_attempt_at = statement_timestamp() + :backoffSeconds * interval '1 second'
        where id = :id
        """,
        Map.of(
            "id",
            event.id(),
            "attempt",
            attempt,
            "error",
            message,
            "backoffSeconds",
            backoffSeconds));
    log.warn(
        "아웃박스 발행 실패. eventId={}, retrySeconds={}, error={}",
        event.eventId(),
        backoffSeconds,
        message);
    return OutboxMetrics.Result.FAIL;
  }

  private static String truncate(String value) {
    String message = value.replace("\0", "");
    int length = Math.min(MAX_ERROR_LENGTH, message.codePointCount(0, message.length()));
    return message.substring(0, message.offsetByCodePoints(0, length));
  }

  private static byte[] bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }

  private record PendingEvent(
      UUID id,
      UUID eventId,
      String aggregateType,
      String aggregateId,
      String eventType,
      String topic,
      String partitionKey,
      String payload,
      int attemptCount) {}

  private static final RowMapper<PendingEvent> ROW_MAPPER =
      (ResultSet rs, int rowNum) ->
          new PendingEvent(
              rs.getObject("id", UUID.class),
              rs.getObject("event_id", UUID.class),
              rs.getString("aggregate_type"),
              rs.getString("aggregate_id"),
              rs.getString("event_type"),
              rs.getString("topic"),
              rs.getString("partition_key"),
              rs.getString("payload"),
              rs.getInt("attempt_count"));
}
