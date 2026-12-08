package com.sprint.deokhugam.common.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.PreparedStatement;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.events", name = "delivery-mode", havingValue = "outbox-kafka")
public class OutboxMetrics {

  static final String PENDING_COUNT = "deokhugam.outbox.pending.count";
  static final String FAILED_COUNT = "deokhugam.outbox.failed.count";
  static final String LAG_SECONDS = "deokhugam.outbox.lag.seconds";
  static final String PUBLISH = "deokhugam.outbox.publish";

  enum Result {
    SUCCESS,
    FAIL,
    DEAD
  }

  private final JdbcTemplate jdbc;
  private final Map<Result, Counter> counters = new EnumMap<>(Result.class);
  private volatile Backlog backlog = new Backlog(0, 0, 0);

  public OutboxMetrics(MeterRegistry registry, JdbcTemplate jdbc) {
    this.jdbc = jdbc;
    Gauge.builder(PENDING_COUNT, this, metrics -> metrics.backlog.count()).register(registry);
    Gauge.builder(FAILED_COUNT, this, metrics -> metrics.backlog.failedCount()).register(registry);
    Gauge.builder(LAG_SECONDS, this, metrics -> metrics.backlog.lagSeconds()).register(registry);
    for (Result result : Result.values()) {
      counters.put(
          result,
          Counter.builder(PUBLISH)
              .tag("result", result.name().toLowerCase(Locale.ROOT))
              .register(registry));
    }
  }

  void record(Result result) {
    counters.get(result).increment();
  }

  @Scheduled(fixedDelay = 15_000)
  void refreshBacklog() {
    try {
      backlog =
          jdbc.query(
              connection -> {
                PreparedStatement statement =
                    connection.prepareStatement(
                        """
                        select count(*) filter (where status = 'PENDING') as pending_count,
                               count(*) filter (where status = 'FAILED') as failed_count,
                               coalesce(
                                   extract(epoch from now() - min(created_at)
                                       filter (where status = 'PENDING')), 0) as lag
                        from outbox_events where status in ('PENDING', 'FAILED')
                        """);
                statement.setQueryTimeout(2);
                return statement;
              },
              rs -> {
                rs.next();
                return new Backlog(
                    rs.getLong("pending_count"),
                    rs.getLong("failed_count"),
                    Math.max(0, rs.getDouble("lag")));
              });
    } catch (DataAccessException e) {
      log.debug("아웃박스 대기 지표 조회 실패", e);
    }
  }

  private record Backlog(long count, long failedCount, double lagSeconds) {}
}
