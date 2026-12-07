package com.sprint.deokhugam.common.outbox;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.InterruptException;
import org.apache.kafka.common.errors.TimeoutException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.kafka.core.KafkaProducerException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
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
  private static final int MAX_BATCHES_PER_POLL = 64;
  private static final Duration MAX_DRAIN_TIME = Duration.ofSeconds(1);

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
      long start = System.nanoTime();
      for (int batch = 0; batch < MAX_BATCHES_PER_POLL; batch++) {
        if (relayBatch() == 0 || System.nanoTime() - start >= MAX_DRAIN_TIME.toNanos()) {
          break;
        }
      }
    } catch (RuntimeException e) {
      log.warn("아웃박스 릴레이 실패", e);
    }
  }

  public int relayBatch() {
    return relayBatch(properties.batchSize());
  }

  int relayBatch(int limit) {
    if (limit <= 0 || Thread.currentThread().isInterrupted()) {
      return 0;
    }
    List<OutboxMetrics.Result> results = transactionTemplate.execute(status -> publishBatch(limit));
    results.forEach(metrics::record);
    return results.size();
  }

  private List<OutboxMetrics.Result> publishBatch(int limit) {
    // 부분 인덱스에서 키별 첫 PENDING 행만 찾고, 백오프와 잠금은 그다음에 확인한다.
    List<PendingEvent> events =
        jdbc.query(
            """
        with recursive heads as (
          (select id, topic, partition_key from outbox_events
           where status = 'PENDING'
           order by topic, partition_key, created_at, id limit 1)
          union all
          select next_head.id, next_head.topic, next_head.partition_key
          from heads
          cross join lateral (
            select id, topic, partition_key from outbox_events
            where status = 'PENDING' and (topic, partition_key) > (heads.topic, heads.partition_key)
            order by topic, partition_key, created_at, id limit 1
          ) next_head
        )
        select e.id, e.event_id, e.aggregate_type, e.aggregate_id, e.event_type, e.topic,
               e.partition_key, e.payload, e.attempt_count
        from heads join outbox_events e on e.id = heads.id
        where e.status = 'PENDING' and e.next_attempt_at <= statement_timestamp()
        order by e.next_attempt_at, e.created_at, e.id
        limit :limit
        for update of e skip locked
        """,
            Map.of("limit", limit),
            ROW_MAPPER);

    List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>(events.size());
    for (PendingEvent event : events) {
      try {
        sends.add(send(event));
      } catch (InterruptException e) {
        Thread.currentThread().interrupt();
        throw e;
      } catch (RuntimeException e) {
        sends.add(CompletableFuture.failedFuture(e));
        // 메타데이터를 얻지 못하면 같은 배치의 나머지 전송에서 다시 대기하지 않는다.
        if (e instanceof TimeoutException || e.getCause() instanceof TimeoutException) {
          break;
        }
      }
    }
    List<UUID> published = new ArrayList<>(events.size());
    List<OutboxMetrics.Result> results = new ArrayList<>(events.size());
    for (int index = 0; index < sends.size(); index++) {
      PendingEvent event = events.get(index);
      try {
        sends.get(index).join();
        published.add(event.id());
        results.add(OutboxMetrics.Result.SUCCESS);
      } catch (CompletionException e) {
        results.add(handleFailure(event, e.getCause()));
      }
    }
    if (!published.isEmpty()) {
      markPublished(published);
    }
    return results;
  }

  private CompletableFuture<SendResult<String, String>> send(PendingEvent event) {
    ProducerRecord<String, String> record =
        new ProducerRecord<>(event.topic(), event.partitionKey(), event.payload());
    record.headers().add(HEADER_EVENT_ID, bytes(event.eventId().toString()));
    record.headers().add(HEADER_EVENT_TYPE, bytes(event.eventType()));
    record.headers().add(HEADER_AGGREGATE_TYPE, bytes(event.aggregateType()));
    record.headers().add(HEADER_AGGREGATE_ID, bytes(event.aggregateId()));
    return kafkaTemplate.send(record);
  }

  private void markPublished(List<UUID> ids) {
    jdbc.update(
        """
        update outbox_events
        set status = 'PUBLISHED', published_at = statement_timestamp(), last_error = null
        where id = any(:ids)
        """,
        Map.of("ids", new SqlArrayValue("uuid", ids.toArray())));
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
