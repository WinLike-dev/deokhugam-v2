package com.sprint.deokhugam.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

// 테스트 JVM 당 Redis 7 컨테이너 하나를 공유한다
@TestConfiguration(proxyBeanMethods = false)
public class RedisTestcontainersConfig {

  private static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

  static {
    REDIS.start();
  }

  // 컨텍스트가 닫혀도 공유 컨테이너를 멈추지 않도록 destroyMethod를 비운다
  @Bean(destroyMethod = "")
  @ServiceConnection(name = "redis")
  public GenericContainer<?> redisContainer() {
    return REDIS;
  }
}
