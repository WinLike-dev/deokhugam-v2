package com.sprint.deokhugam.common.lock;

import java.util.function.Supplier;

// 작업 안에서 전략에 맞는 조회를 고른다. 비관적 락이면 행 락 조회, 그 외에는 일반 조회
public final class LockContext {

  private final LockStrategy strategy;
  private final LockResource resource;
  private final LockMetrics metrics;

  LockContext(LockStrategy strategy, LockResource resource, LockMetrics metrics) {
    this.strategy = strategy;
    this.resource = resource;
    this.metrics = metrics;
  }

  public boolean rowLock() {
    return strategy == LockStrategy.PESSIMISTIC;
  }

  public boolean optimisticRetry() {
    return strategy == LockStrategy.OPTIMISTIC_RETRY;
  }

  // 비관적 락 전략일 때만 행 락을 건다. 다른 전략은 이미 락이나 버전으로 보호된다
  public void lockRow(Supplier<?> lockingRead) {
    if (rowLock()) {
      metrics.timeRowLock(resource, lockingRead);
    }
  }

  public <T> T load(Supplier<T> lockingRead, Supplier<T> plainRead) {
    return rowLock() ? metrics.timeRowLock(resource, lockingRead) : plainRead.get();
  }
}
