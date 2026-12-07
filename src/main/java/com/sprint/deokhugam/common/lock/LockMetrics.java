package com.sprint.deokhugam.common.lock;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

// Prometheus에서 Timer는 deokhugam_lock_acquire_seconds, Counter는 deokhugam_lock_acquire_total로 노출된다
@Component
public class LockMetrics {

  static final String NAME = "deokhugam.lock.acquire";

  private final MeterRegistry registry;

  public LockMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  public void acquired(LockStrategy strategy, LockResource resource, long elapsedNanos) {
    Timer.builder(NAME)
        .tag("strategy", strategy.getTag())
        .tag("resource", resource.getTag())
        .register(registry)
        .record(elapsedNanos, TimeUnit.NANOSECONDS);
    count(strategy, resource, LockOutcome.ACQUIRED);
  }

  public void count(LockStrategy strategy, LockResource resource, LockOutcome outcome) {
    Counter.builder(NAME)
        .tag("strategy", strategy.getTag())
        .tag("resource", resource.getTag())
        .tag("outcome", outcome.tag())
        .register(registry)
        .increment();
  }

  // SELECT ... FOR UPDATE가 돌아올 때까지를 행 락 대기 시간으로 본다
  public <T> T timeRowLock(LockResource resource, Supplier<T> lockingRead) {
    long start = System.nanoTime();
    T result;
    try {
      result = lockingRead.get();
    } catch (DataAccessException e) {
      count(LockStrategy.PESSIMISTIC, resource, LockOutcome.ERROR);
      throw e;
    }
    acquired(LockStrategy.PESSIMISTIC, resource, System.nanoTime() - start);
    return result;
  }
}
