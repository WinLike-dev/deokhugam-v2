package com.sprint.deokhugam.common.search;

import com.sprint.deokhugam.common.exception.BusinessException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// QueryDSL과 Elasticsearch 중 설정된 엔진으로 보내고, ES 장애면 QueryDSL로 돌린다
@Slf4j
@RequiredArgsConstructor
public class SearchExecutor {

  private final SearchProperties properties;
  private final CircuitBreaker esSearchCircuitBreaker;
  private final SearchMetrics metrics;

  public <T> T execute(String target, Supplier<T> esSearch, Supplier<T> querydslSearch) {
    if (properties.getEngine() == SearchEngine.QUERYDSL) {
      long start = System.nanoTime();
      T result = querydslSearch.get();
      metrics.record(SearchEngine.QUERYDSL, target, false, System.nanoTime() - start);
      return result;
    }

    try {
      long start = System.nanoTime();
      T result = esSearchCircuitBreaker.executeSupplier(esSearch);
      metrics.record(SearchEngine.ELASTICSEARCH, target, false, System.nanoTime() - start);
      return result;
    } catch (BusinessException e) {
      throw e;
    } catch (RuntimeException e) {
      if (!properties.isFallbackEnabled()) {
        throw e;
      }
      log.warn("Elasticsearch 검색 실패, QueryDSL로 대체합니다. target={}, cause={}", target, e.toString());
      long start = System.nanoTime();
      T result = querydslSearch.get();
      metrics.record(SearchEngine.QUERYDSL, target, true, System.nanoTime() - start);
      return result;
    }
  }
}
