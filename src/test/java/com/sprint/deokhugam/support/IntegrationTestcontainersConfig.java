package com.sprint.deokhugam.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;

// @SpringBootTest 통합 테스트에서 공통 인프라 컨테이너를 한 번에 연결한다
@TestConfiguration(proxyBeanMethods = false)
@Import({
  PostgresTestcontainersConfig.class,
  RedisTestcontainersConfig.class,
  KafkaTestcontainersConfig.class
})
public class IntegrationTestcontainersConfig {}
