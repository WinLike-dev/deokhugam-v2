package com.sprint.deokhugam.common.search;

import co.elastic.clients.transport.rest5_client.Rest5ClientOptions;
import co.elastic.clients.transport.rest5_client.low_level.RequestOptions;
import com.sprint.deokhugam.common.exception.BusinessException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// resilience4j 스타터 대신 Registry를 직접 만들어 Spring Boot 4와의 버전 충돌을 피한다
@Configuration
@EnableConfigurationProperties(SearchProperties.class)
public class SearchConfig {

  public static final String ES_SEARCH = "esSearch";

  // Boot 4.1의 ES 클라이언트 9.x는 기본 헤더가 compatible-with=9라 8.x 서버가 400으로 거절한다
  @Bean
  public Rest5ClientOptions rest5ClientOptions() {
    RequestOptions.Builder options = RequestOptions.DEFAULT.toBuilder();
    options.addHeader("Accept", "application/vnd.elasticsearch+json; compatible-with=8");
    options.addHeader("Content-Type", "application/vnd.elasticsearch+json; compatible-with=8");
    return new Rest5ClientOptions(options.build(), false);
  }

  @Bean
  public CircuitBreakerRegistry circuitBreakerRegistry(SearchProperties properties) {
    SearchProperties.CircuitBreakerSettings settings = properties.getCircuitBreaker();
    CircuitBreakerConfig config =
        CircuitBreakerConfig.custom()
            .slidingWindowSize(settings.getSlidingWindowSize())
            .minimumNumberOfCalls(settings.getMinimumNumberOfCalls())
            .failureRateThreshold(settings.getFailureRateThreshold())
            .waitDurationInOpenState(settings.getWaitDurationInOpenState())
            .permittedNumberOfCallsInHalfOpenState(settings.getPermittedCallsInHalfOpenState())
            .slowCallDurationThreshold(settings.getSlowCallDurationThreshold())
            .slowCallRateThreshold(settings.getSlowCallRateThreshold())
            // 4xx 입력 오류는 회로 실패로 세지 않는다
            .ignoreExceptions(BusinessException.class)
            .build();
    return CircuitBreakerRegistry.of(config);
  }

  @Bean
  public CircuitBreaker esSearchCircuitBreaker(CircuitBreakerRegistry registry) {
    return registry.circuitBreaker(ES_SEARCH);
  }

  @Bean
  public TaggedCircuitBreakerMetrics taggedCircuitBreakerMetrics(
      CircuitBreakerRegistry registry, MeterRegistry meterRegistry) {
    TaggedCircuitBreakerMetrics metrics =
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry);
    metrics.bindTo(meterRegistry);
    return metrics;
  }

  @Bean
  public SearchExecutor searchExecutor(
      SearchProperties properties, CircuitBreaker esSearchCircuitBreaker, SearchMetrics metrics) {
    return new SearchExecutor(properties, esSearchCircuitBreaker, metrics);
  }
}
