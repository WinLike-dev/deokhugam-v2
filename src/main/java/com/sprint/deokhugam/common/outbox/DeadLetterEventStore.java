package com.sprint.deokhugam.common.outbox;

import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// .DLT로 보낸 이벤트를 기록하고 ADMIN이 조회·재발행할 수 있게 한다
@Repository
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
public class DeadLetterEventStore {

  private static final int MAX_ERROR_LENGTH = 1000;

  private final NamedParameterJdbcTemplate jdbc;

  public boolean recordFailed(
      UUID id,
      UUID eventId,
      String consumerGroup,
      String originalTopic,
      String dltTopic,
      String partitionKey,
      String eventType,
      String payload,
      String errorMessage) {
    return jdbc.update(
            """
        insert into dead_letter_events
            (id, event_id, consumer_group, original_topic, dlt_topic, partition_key, event_type,
             payload, error_message, status, failed_at)
        values
            (:id, :eventId, :group, :originalTopic, :dltTopic, :partitionKey, :eventType,
             :payload, :errorMessage, 'FAILED', statement_timestamp())
        on conflict (id) do nothing
        """,
            params(
                "id", id,
                "eventId", eventId,
                "group", consumerGroup,
                "originalTopic", originalTopic,
                "dltTopic", dltTopic,
                "partitionKey", partitionKey,
                "eventType", eventType,
                "payload", payload,
                "errorMessage", truncate(errorMessage)))
        == 1;
  }

  public List<DeadLetterEvent> find(String status, int limit) {
    return jdbc.query(
        """
        select * from dead_letter_events
        where (cast(:status as varchar) is null or status = :status)
        order by failed_at desc, id desc
        limit :limit
        """,
        params("status", status, "limit", limit),
        ROW_MAPPER);
  }

  public boolean exists(UUID id) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select exists (select 1 from dead_letter_events where id = :id)",
            Map.of("id", id),
            Boolean.class));
  }

  public Optional<DeadLetterEvent> markReplayed(UUID id) {
    return jdbc
        .query(
            """
        update dead_letter_events
        set status = 'REPLAYED', replayed_at = statement_timestamp()
        where id = :id and status = 'FAILED'
        returning *
        """,
            Map.of("id", id),
            ROW_MAPPER)
        .stream()
        .findFirst();
  }

  private static String truncate(String value) {
    if (value == null) {
      return null;
    }
    String message = value.replace("\0", "");
    int length = Math.min(MAX_ERROR_LENGTH, message.codePointCount(0, message.length()));
    return message.substring(0, message.offsetByCodePoints(0, length));
  }

  private static Map<String, Object> params(Object... keyValues) {
    Map<String, Object> map = new HashMap<>();
    for (int i = 0; i < keyValues.length; i += 2) {
      map.put((String) keyValues[i], keyValues[i + 1]);
    }
    return map;
  }

  private static final RowMapper<DeadLetterEvent> ROW_MAPPER =
      (ResultSet rs, int rowNum) ->
          new DeadLetterEvent(
              rs.getObject("id", UUID.class),
              rs.getObject("event_id", UUID.class),
              rs.getString("consumer_group"),
              rs.getString("original_topic"),
              rs.getString("dlt_topic"),
              rs.getString("partition_key"),
              rs.getString("event_type"),
              rs.getString("payload"),
              rs.getString("error_message"),
              rs.getString("status"),
              rs.getObject("failed_at", OffsetDateTime.class),
              rs.getObject("replayed_at", OffsetDateTime.class));
}
