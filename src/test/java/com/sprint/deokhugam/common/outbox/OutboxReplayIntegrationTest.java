package com.sprint.deokhugam.common.outbox;

import static com.sprint.deokhugam.support.SecurityTestHelper.authAdmin;
import static com.sprint.deokhugam.support.SecurityTestHelper.authUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

// FAILED 아웃박스를 ADMIN이 PENDING으로 재큐잉하고 실패 게이지가 줄어드는지 확인한다
@SpringBootTest(properties = {"app.events.delivery-mode=outbox-kafka", "app.outbox.enabled=false"})
@AutoConfigureMockMvc
@AutoConfigureMetrics
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class OutboxReplayIntegrationTest {

  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired OutboxMetrics metrics;
  @Autowired MeterRegistry registry;

  @BeforeEach
  void setUp() {
    jdbc.update("delete from outbox_events");
  }

  @AfterEach
  void tearDown() {
    jdbc.update("delete from outbox_events");
  }

  @Test
  @DisplayName("ADMIN이 FAILED 아웃박스를 전체 또는 단건으로 재큐잉한다")
  void adminReplaysFailedOutbox() throws Exception {
    UUID first = insertFailed();
    UUID second = insertFailed();
    metrics.refreshBacklog();
    assertThat(registry.get("deokhugam.outbox.failed.count").gauge().value()).isEqualTo(2);

    mvc.perform(post("/api/admin/dlq/outbox/{id}/replay", first).with(authUser(UUID.randomUUID())))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/admin/dlq/outbox/{id}/replay", first).with(authAdmin(UUID.randomUUID())))
        .andExpect(status().isOk());
    assertPending(first);

    mvc.perform(post("/api/admin/dlq/outbox/replay").with(authAdmin(UUID.randomUUID())))
        .andExpect(status().isOk());
    assertPending(second);

    metrics.refreshBacklog();
    assertThat(registry.get("deokhugam.outbox.failed.count").gauge().value()).isZero();
  }

  private UUID insertFailed() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        insert into outbox_events
            (id, event_id, aggregate_type, aggregate_id, event_type, topic, partition_key,
             payload, status, attempt_count, next_attempt_at, last_error, created_at)
        values
            (?, ?, 'book', ?, 'BOOK_CREATED', 'deokhugam.book', ?,
             '{}', 'FAILED', 10, statement_timestamp(), 'boom', statement_timestamp())
        """,
        id,
        UUID.randomUUID(),
        id.toString(),
        id.toString());
    return id;
  }

  private void assertPending(UUID id) {
    Map<String, Object> row =
        jdbc.queryForMap(
            """
            select status, attempt_count, next_attempt_at, last_error
            from outbox_events where id = ?
            """,
            id);
    assertThat(row.get("status")).isEqualTo("PENDING");
    assertThat(((Number) row.get("attempt_count")).intValue()).isZero();
    assertThat(row.get("next_attempt_at")).isNotNull();
    assertThat(row.get("last_error")).isNull();
  }
}
