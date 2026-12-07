package com.sprint.deokhugam.support;

import com.sprint.deokhugam.common.lock.DistributedLockExecutor;
import com.sprint.deokhugam.common.lock.LockMetrics;
import com.sprint.deokhugam.common.lock.LockProperties;
import com.sprint.deokhugam.common.lock.LockStrategy;
import com.sprint.deokhugam.common.lock.LockTemplate;
import com.sprint.deokhugam.common.lock.OptimisticRetryExecutor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

// 단위 테스트에서 DB·Redis 없이 LockTemplate 작업을 그대로 실행한다
public final class LockTestSupport {

  private LockTestSupport() {}

  public static LockTemplate pessimistic() {
    return template(LockStrategy.PESSIMISTIC);
  }

  public static LockTemplate template(LockStrategy strategy) {
    LockProperties properties =
        new LockProperties(
            strategy,
            strategy,
            new LockProperties.Optimistic(3, Duration.ofMillis(1), Duration.ofMillis(2)),
            new LockProperties.Redisson(Duration.ofSeconds(1), Duration.ofMillis(-1)));
    LockMetrics metrics = new LockMetrics(new SimpleMeterRegistry());
    PlatformTransactionManager transactions = new NoOpTransactionManager();
    return new LockTemplate(
        properties,
        transactions,
        new OptimisticRetryExecutor(transactions, properties, metrics),
        new DistributedLockExecutor(null, transactions, properties, metrics),
        metrics);
  }

  private static final class NoOpTransactionManager extends AbstractPlatformTransactionManager {

    @Override
    protected Object doGetTransaction() {
      return new Object();
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {}

    @Override
    protected void doCommit(DefaultTransactionStatus status) {}

    @Override
    protected void doRollback(DefaultTransactionStatus status) {}
  }
}
