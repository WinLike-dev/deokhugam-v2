package com.sprint.deokhugam.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;

// 테스트 JVM 당 PostgreSQL 15 컨테이너 하나를 공유한다
@TestConfiguration(proxyBeanMethods = false)
public class PostgresTestcontainersConfig {

  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:15-alpine") {
        // Spring TestContext 캐시 축출 시 SmartLifecycle이 공유 컨테이너를 끄지 않게 막는다 (종료 시 Ryuk 정리)
        @Override
        public void stop() {}
      }.withDatabaseName("deokhugam_test")
          .withUsername("deokhugam")
          .withPassword("test-password")
          .withCommand("postgres", "-c", "max_connections=200");

  static {
    POSTGRES.start();
  }

  // 컨텍스트가 닫혀도 공유 컨테이너를 멈추지 않도록 destroyMethod를 비운다
  @Bean(destroyMethod = "")
  @ServiceConnection
  public PostgreSQLContainer postgresContainer() {
    return POSTGRES;
  }
}
