package com.sprint.deokhugam.common.search;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

// Prometheus에서 Timer는 deokhugam_search_query_seconds, Counter는 deokhugam_search_query_total로 노출된다
@Component
public class SearchMetrics {

  static final String NAME = "deokhugam.search.query";

  private final MeterRegistry registry;

  public SearchMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  public void record(SearchEngine engine, String target, boolean fallback, long elapsedNanos) {
    Timer.builder(NAME)
        .tag("engine", engine.tag())
        .tag("target", target)
        .register(registry)
        .record(elapsedNanos, TimeUnit.NANOSECONDS);
    Counter.builder(NAME)
        .tag("engine", engine.tag())
        .tag("target", target)
        .tag("fallback", String.valueOf(fallback))
        .register(registry)
        .increment();
  }
}
