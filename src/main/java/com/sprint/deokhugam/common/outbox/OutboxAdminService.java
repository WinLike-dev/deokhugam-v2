package com.sprint.deokhugam.common.outbox;

import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 발행을 포기한 FAILED 아웃박스 행을 ADMIN이 다시 PENDING으로 돌린다
@Service
@Transactional
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
public class OutboxAdminService {

  private static final String REPLAY_FAILED_SQL =
      """
      update outbox_events
      set status = 'PENDING', attempt_count = 0, next_attempt_at = statement_timestamp(),
          last_error = null, published_at = null
      where status = 'FAILED'
      """;

  private final NamedParameterJdbcTemplate jdbc;

  public int replayFailed() {
    return jdbc.update(REPLAY_FAILED_SQL, Map.of());
  }

  public int replayFailed(UUID id) {
    return jdbc.update(REPLAY_FAILED_SQL + "and id = :id", Map.of("id", id));
  }
}
