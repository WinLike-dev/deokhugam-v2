package com.sprint.deokhugam.common.outbox;

import com.sprint.deokhugam.common.batch.BatchScheduleLock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

// PUBLISHED 아웃박스를 보존 기간(기본 7d)이 지난 것만 청크 단위로 지운다
@Slf4j
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxCleanupScheduler {

  static final String JOB_NAME = "outboxCleanup";
  private static final int CHUNK_SIZE = 500;

  private final NamedParameterJdbcTemplate jdbc;
  private final TransactionTemplate transactionTemplate;
  private final BatchScheduleLock lock;
  private final OutboxProperties properties;

  @Scheduled(cron = "0 0 3 * * *", zone = "Asia/Seoul")
  public void cleanup() {
    if (!properties.enabled()) {
      return;
    }
    lock.tryRun(
        JOB_NAME,
        Duration.ZERO,
        () -> {
          int deleted = cleanupPublished(Instant.now().minus(properties.retention()));
          if (deleted > 0) {
            log.info("아웃박스 보존 정리 완료. deleted={}", deleted);
          }
        });
  }

  public int cleanupPublished(Instant cutoff) {
    int total = 0;
    int deleted;
    do {
      Integer chunk =
          transactionTemplate.execute(
              status ->
                  jdbc.update(
                      """
                      delete from outbox_events
                      where id in (
                          select id from outbox_events
                          where status = 'PUBLISHED' and published_at < :cutoff
                          order by published_at asc
                          limit :chunkSize
                      )
                      """,
                      Map.of("cutoff", cutoff.atOffset(ZoneOffset.UTC), "chunkSize", CHUNK_SIZE)));
      deleted = chunk == null ? 0 : chunk;
      total += deleted;
    } while (deleted == CHUNK_SIZE);
    return total;
  }
}
