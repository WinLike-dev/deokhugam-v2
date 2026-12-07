package com.sprint.deokhugam.common.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class SearchExecutorTest {

  private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
  private final SearchMetrics metrics = new SearchMetrics(meterRegistry);

  private SearchExecutor executor(SearchEngine engine, boolean fallbackEnabled) {
    SearchProperties properties = new SearchProperties();
    properties.setEngine(engine);
    properties.setFallbackEnabled(fallbackEnabled);
    properties.getCircuitBreaker().setMinimumNumberOfCalls(1);
    properties.getCircuitBreaker().setSlidingWindowSize(2);
    properties.getCircuitBreaker().setWaitDurationInOpenState(Duration.ofSeconds(30));
    CircuitBreakerRegistry registry = new SearchConfig().circuitBreakerRegistry(properties);
    return new SearchExecutor(properties, registry.circuitBreaker(SearchConfig.ES_SEARCH), metrics);
  }

  private double counter(SearchEngine engine, boolean fallback) {
    return meterRegistry
        .get(SearchMetrics.NAME)
        .tag("engine", engine.tag())
        .tag("target", "books")
        .tag("fallback", String.valueOf(fallback))
        .counter()
        .count();
  }

  @Test
  void QueryDSL_엔진이면_Elasticsearch를_부르지_않는다() {
    SearchExecutor executor = executor(SearchEngine.QUERYDSL, true);

    String result = executor.execute("books", () -> "es", () -> "querydsl");

    assertThat(result).isEqualTo("querydsl");
    assertThat(counter(SearchEngine.QUERYDSL, false)).isEqualTo(1);
  }

  @Test
  void Elasticsearch_성공은_ES_메트릭으로_남는다() {
    SearchExecutor executor = executor(SearchEngine.ELASTICSEARCH, true);

    String result = executor.execute("books", () -> "es", () -> "querydsl");

    assertThat(result).isEqualTo("es");
    assertThat(counter(SearchEngine.ELASTICSEARCH, false)).isEqualTo(1);
  }

  @Test
  void ES_실패는_QueryDSL로_대체하고_fallback_메트릭을_남긴다() {
    SearchExecutor executor = executor(SearchEngine.ELASTICSEARCH, true);

    String result =
        executor.execute(
            "books",
            () -> {
              throw new IllegalStateException("ES down");
            },
            () -> "querydsl");

    assertThat(result).isEqualTo("querydsl");
    assertThat(counter(SearchEngine.QUERYDSL, true)).isEqualTo(1);
  }

  @Test
  void fallback이_꺼져_있으면_ES_예외를_그대로_던진다() {
    SearchExecutor executor = executor(SearchEngine.ELASTICSEARCH, false);

    assertThatThrownBy(
            () ->
                executor.execute(
                    "books",
                    () -> {
                      throw new IllegalStateException("ES down");
                    },
                    () -> "querydsl"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void BusinessException은_fallback하지_않고_회로도_열지_않는다() {
    SearchProperties properties = new SearchProperties();
    properties.setEngine(SearchEngine.ELASTICSEARCH);
    properties.setFallbackEnabled(true);
    properties.getCircuitBreaker().setMinimumNumberOfCalls(1);
    properties.getCircuitBreaker().setSlidingWindowSize(2);
    CircuitBreakerRegistry registry = new SearchConfig().circuitBreakerRegistry(properties);
    CircuitBreaker circuitBreaker = registry.circuitBreaker(SearchConfig.ES_SEARCH);
    SearchExecutor executor = new SearchExecutor(properties, circuitBreaker, metrics);

    assertThatThrownBy(
            () ->
                executor.execute(
                    "books",
                    () -> {
                      throw new BusinessException(CommonErrorCode.INVALID_INPUT);
                    },
                    () -> "querydsl"))
        .isInstanceOf(BusinessException.class);
    assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
  }
}
