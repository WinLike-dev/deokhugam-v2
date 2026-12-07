package com.sprint.deokhugam.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

// 빈 PostgreSQL에 Flyway 마이그레이션과 Hibernate validate가 함께 통과하는지 확인한다
@SpringBootTest
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class FlywayMigrationTest {

  @Autowired private Flyway flyway;
  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("Flyway 마이그레이션이 적용되고 핵심 테이블·컬럼·부분 인덱스·배치 메타데이터가 생성된다")
  void migrationsApplied() {
    MigrationInfo current = flyway.info().current();
    assertThat(current).isNotNull();
    assertThat(current.getVersion().getVersion()).isEqualTo("7");

    List<String> tables =
        jdbcTemplate.queryForList(
            "select tablename from pg_tables where schemaname = 'public'", String.class);
    assertThat(tables)
        .contains(
            "users",
            "books",
            "reviews",
            "review_likes",
            "comments",
            "notifications",
            "popular_books",
            "popular_reviews",
            "user_social_accounts",
            "outbox_events",
            "processed_events",
            "dead_letter_events",
            "batch_job_instance",
            "batch_job_execution",
            "batch_job_execution_params",
            "batch_job_execution_context",
            "batch_step_execution",
            "batch_step_execution_context");

    // Spring Batch 메타데이터 시퀀스도 Flyway가 만든다 (spring.batch.jdbc.initialize-schema=never)
    assertThat(
            jdbcTemplate.queryForList(
                "select sequence_name from information_schema.sequences"
                    + " where sequence_schema = 'public'",
                String.class))
        .contains("batch_job_instance_seq", "batch_job_execution_seq", "batch_step_execution_seq");

    List<String> userColumns =
        jdbcTemplate.queryForList(
            "select column_name from information_schema.columns where table_name = 'users'",
            String.class);
    assertThat(userColumns).contains("role");
    assertThat(
            jdbcTemplate.queryForObject(
                """
                select is_nullable from information_schema.columns
                where table_schema = 'public' and table_name = 'users' and column_name = 'password'
                """,
                String.class))
        .isEqualTo("YES");

    List<String> socialAccountConstraints =
        jdbcTemplate.queryForList(
            """
            select constraint_name from information_schema.table_constraints
            where table_schema = 'public' and table_name = 'user_social_accounts'
            """,
            String.class);
    assertThat(socialAccountConstraints)
        .contains(
            "pk_user_social_accounts",
            "fk_user_social_accounts_user",
            "uk_user_social_accounts_provider_user");

    List<String> indexes =
        jdbcTemplate.queryForList(
            "select indexname from pg_indexes where schemaname = 'public'", String.class);
    assertThat(indexes)
        .contains(
            "idx_reviews_created_at_id",
            "idx_reviews_rating_created_at_id",
            "idx_notifications_confirmed_at",
            "idx_popular_reviews_period_rank",
            "idx_user_social_accounts_user_id",
            "uk_reviews_user_book_active",
            "idx_users_ranking_daily",
            "idx_users_ranking_weekly",
            "idx_users_ranking_monthly",
            "idx_users_ranking_all_time");

    List<String> outboxConstraints =
        jdbcTemplate.queryForList(
            """
            select constraint_name from information_schema.table_constraints
            where table_schema = 'public' and table_name = 'outbox_events'
            """,
            String.class);
    assertThat(outboxConstraints)
        .contains(
            "pk_outbox_events",
            "uk_outbox_events_event_id",
            "ck_outbox_events_status",
            "ck_outbox_events_attempt_count",
            "ck_outbox_events_published_at");
    assertThat(indexes)
        .contains(
            "idx_outbox_events_pending",
            "idx_outbox_events_pending_key",
            "idx_outbox_events_published_at");
    assertThat(
            jdbcTemplate.queryForObject(
                "select indexdef from pg_indexes where indexname = 'idx_outbox_events_pending'",
                String.class))
        .contains("(next_attempt_at, created_at, id)", "PENDING");
    assertThat(
            jdbcTemplate.queryForObject(
                "select indexdef from pg_indexes where indexname = 'idx_outbox_events_pending_key'",
                String.class))
        .contains("(topic, partition_key, created_at, id)", "PENDING");
    assertThat(
            jdbcTemplate.queryForObject(
                "select indexdef from pg_indexes where indexname = 'idx_outbox_events_published_at'",
                String.class))
        .contains("(published_at)", "PUBLISHED");

    // 활성 리뷰 중복 방지는 논리 삭제 행을 뺀 부분 유니크 인덱스여야 한다
    assertThat(
            jdbcTemplate.queryForObject(
                "select indexdef from pg_indexes where indexname = 'uk_reviews_user_book_active'",
                String.class))
        .contains("UNIQUE", "(user_id, book_id)", "WHERE (deleted_at IS NULL)");
    assertThat(
            jdbcTemplate.queryForObject(
                """
                select column_default from information_schema.columns
                where table_schema = 'public' and table_name = 'reviews' and column_name = 'version'
                """,
                String.class))
        .isEqualTo("0");

    // 멱등 소비: (이벤트, 그룹) 복합 기본키
    assertThat(
            jdbcTemplate.queryForList(
                """
                select constraint_name from information_schema.table_constraints
                where table_schema = 'public' and table_name = 'processed_events'
                """,
                String.class))
        .contains("pk_processed_events");

    List<String> deadLetterConstraints =
        jdbcTemplate.queryForList(
            """
            select constraint_name from information_schema.table_constraints
            where table_schema = 'public' and table_name = 'dead_letter_events'
            """,
            String.class);
    assertThat(deadLetterConstraints)
        .contains("pk_dead_letter_events", "ck_dead_letter_events_status");
    assertThat(
            jdbcTemplate.queryForObject(
                "select column_default from information_schema.columns"
                    + " where table_schema = 'public' and table_name = 'dead_letter_events'"
                    + " and column_name = 'failed_at'",
                String.class))
        .isEqualTo("now()");
    assertThat(indexes).contains("idx_dead_letter_events_status_failed_at");
    assertThat(
            jdbcTemplate.queryForObject(
                "select indexdef from pg_indexes"
                    + " where indexname = 'idx_dead_letter_events_status_failed_at'",
                String.class))
        .contains("(status, failed_at DESC)");

    // 도서가 지워지면 인기 도서 행도 DB가 함께 지운다
    assertThat(
            jdbcTemplate.queryForObject(
                """
                select delete_rule from information_schema.referential_constraints
                where constraint_schema = 'public' and constraint_name = 'fk_popular_books_book'
                """,
                String.class))
        .isEqualTo("CASCADE");
  }
}
