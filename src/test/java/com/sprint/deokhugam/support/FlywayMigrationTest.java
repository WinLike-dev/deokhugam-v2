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

// 빈 PostgreSQL에 Flyway V1 마이그레이션과 Hibernate validate가 함께 통과하는지 확인한다
@SpringBootTest
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class FlywayMigrationTest {

  @Autowired private Flyway flyway;
  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("Flyway 마이그레이션이 적용되고 핵심 테이블·컬럼·부분 인덱스가 생성된다")
  void migrationsApplied() {
    MigrationInfo current = flyway.info().current();
    assertThat(current).isNotNull();
    assertThat(current.getVersion().getVersion()).isEqualTo("2");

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
            "popular_reviews");

    List<String> userColumns =
        jdbcTemplate.queryForList(
            "select column_name from information_schema.columns where table_name = 'users'",
            String.class);
    assertThat(userColumns).contains("role");

    List<String> indexes =
        jdbcTemplate.queryForList(
            "select indexname from pg_indexes where schemaname = 'public'", String.class);
    assertThat(indexes)
        .contains(
            "idx_reviews_created_at_id",
            "idx_reviews_rating_created_at_id",
            "idx_notifications_confirmed_at",
            "idx_popular_reviews_period_rank");
  }
}
