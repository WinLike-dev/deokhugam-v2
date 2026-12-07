package com.sprint.deokhugam.common.lock;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// 락 획득 → 새 트랜잭션 실행·커밋 → 락 해제. 커밋 전에 락이 풀리면 다음 요청이 커밋 전 값을 읽는다
@Component
public class DistributedLockExecutor {

  private final RedissonClient redisson;
  private final TransactionTemplate transaction;
  private final LockProperties properties;
  private final LockMetrics metrics;

  public DistributedLockExecutor(
      RedissonClient redisson,
      PlatformTransactionManager transactionManager,
      LockProperties properties,
      LockMetrics metrics) {
    this.redisson = redisson;
    this.transaction = LockTransactions.requiresNew(transactionManager);
    this.properties = properties;
    this.metrics = metrics;
  }

  public <T> T execute(LockResource resource, Object key, Supplier<T> task) {
    RLock lock = redisson.getLock(resource.key(key));
    acquire(lock, resource);
    try {
      return transaction.execute(status -> task.get());
    } finally {
      if (lock.isHeldByCurrentThread()) {
        lock.unlock();
      }
    }
  }

  private void acquire(RLock lock, LockResource resource) {
    long start = System.nanoTime();
    boolean acquired;
    try {
      acquired =
          lock.tryLock(
              properties.redisson().waitTime().toMillis(),
              properties.redisson().leaseTime().toMillis(),
              TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      metrics.count(LockStrategy.REDISSON, resource, LockOutcome.ERROR);
      throw new BusinessException(
          CommonErrorCode.CONFLICT, "락 대기 중 인터럽트. key=" + lock.getName(), e);
    } catch (RuntimeException e) {
      metrics.count(LockStrategy.REDISSON, resource, LockOutcome.ERROR);
      throw e;
    }
    if (!acquired) {
      metrics.count(LockStrategy.REDISSON, resource, LockOutcome.TIMEOUT);
      throw new BusinessException(CommonErrorCode.CONFLICT, "락 대기 시간 초과. key=" + lock.getName());
    }
    metrics.acquired(LockStrategy.REDISSON, resource, System.nanoTime() - start);
  }
}
