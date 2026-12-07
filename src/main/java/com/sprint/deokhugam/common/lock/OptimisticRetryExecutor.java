package com.sprint.deokhugam.common.lock;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// 시도마다 새 트랜잭션을 열고, 버전 충돌이면 지수 백오프 + jitter 후 처음부터 다시 읽는다
@Component
public class OptimisticRetryExecutor {

  private static final String UNIQUE_VIOLATION = "23505";

  private final TransactionTemplate transaction;
  private final LockProperties properties;
  private final LockMetrics metrics;

  public OptimisticRetryExecutor(
      PlatformTransactionManager transactionManager,
      LockProperties properties,
      LockMetrics metrics) {
    this.transaction = LockTransactions.requiresNew(transactionManager);
    this.properties = properties;
    this.metrics = metrics;
  }

  public <T> T execute(LockResource resource, Supplier<T> task) {
    LockProperties.Optimistic policy = properties.optimistic();
    long start = System.nanoTime();
    for (int attempt = 1; ; attempt++) {
      try {
        T result = transaction.execute(status -> task.get());
        metrics.acquired(LockStrategy.OPTIMISTIC_RETRY, resource, System.nanoTime() - start);
        return result;
      } catch (RuntimeException e) {
        if (!isConflict(e)) {
          throw e;
        }
        if (attempt >= policy.maxAttempts()) {
          metrics.count(LockStrategy.OPTIMISTIC_RETRY, resource, LockOutcome.RETRY_EXHAUSTED);
          throw new BusinessException(
              CommonErrorCode.CONFLICT,
              "재시도 " + attempt + "회 모두 충돌. resource=" + resource.getTag(),
              e);
        }
        metrics.count(LockStrategy.OPTIMISTIC_RETRY, resource, LockOutcome.RETRY);
        sleep(backoffMillis(attempt, policy));
      }
    }
  }

  // 같은 행을 처음 만드는 요청끼리 부딪힌 UNIQUE 위반도 다시 읽으면 해결되므로 재시도한다
  static boolean isConflict(RuntimeException e) {
    if (e instanceof OptimisticLockingFailureException) {
      return true;
    }
    return e instanceof DataIntegrityViolationException violation
        && violation.getMostSpecificCause() instanceof SQLException sql
        && UNIQUE_VIOLATION.equals(sql.getSQLState());
  }

  // full jitter: 0 ~ min(max, initial * 2^(attempt-1)) 사이에서 고른다
  static long backoffMillis(int attempt, LockProperties.Optimistic policy) {
    long ceiling = policy.initialBackoff().toMillis() << Math.min(attempt - 1, 20);
    long cap = Math.min(policy.maxBackoff().toMillis(), ceiling);
    return ThreadLocalRandom.current().nextLong(cap + 1);
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new BusinessException(CommonErrorCode.CONFLICT, "재시도 대기 중 인터럽트", e);
    }
  }
}
