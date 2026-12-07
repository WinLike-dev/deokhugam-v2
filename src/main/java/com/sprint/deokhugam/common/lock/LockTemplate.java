package com.sprint.deokhugam.common.lock;

import java.util.function.Function;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// 자원별 설정 전략으로 작업을 실행한다. 트랜잭션은 여기서 열기 때문에 호출하는 쪽은 트랜잭션 밖이어야 한다
@Component
@EnableConfigurationProperties(LockProperties.class)
public class LockTemplate {

  private final LockProperties properties;
  private final TransactionTemplate transaction;
  private final OptimisticRetryExecutor optimistic;
  private final DistributedLockExecutor distributed;
  private final LockMetrics metrics;

  public LockTemplate(
      LockProperties properties,
      PlatformTransactionManager transactionManager,
      OptimisticRetryExecutor optimistic,
      DistributedLockExecutor distributed,
      LockMetrics metrics) {
    this.properties = properties;
    this.transaction = LockTransactions.requiresNew(transactionManager);
    this.optimistic = optimistic;
    this.distributed = distributed;
    this.metrics = metrics;
  }

  public <T> T execute(LockResource resource, Object key, Function<LockContext, T> task) {
    LockStrategy strategy = properties.strategy(resource);
    LockContext context = new LockContext(strategy, resource, metrics);
    return switch (strategy) {
      case OPTIMISTIC_RETRY -> optimistic.execute(resource, () -> task.apply(context));
      case PESSIMISTIC -> transaction.execute(status -> task.apply(context));
      case REDISSON -> distributed.execute(resource, key, () -> task.apply(context));
    };
  }
}
