package com.sprint.deokhugam.common.cache;

import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class CacheTransactions {

  @Transactional(readOnly = true)
  public <T> T read(Supplier<T> query) {
    return query.get();
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public <T> T readSnapshot(Supplier<T> query) {
    return query.get();
  }

  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public void outsideTransaction(Runnable task) {
    task.run();
  }

  static void afterCommit(Runnable task) {
    if (TransactionSynchronizationManager.isActualTransactionActive()
        && TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              task.run();
            }
          });
    } else {
      task.run();
    }
  }
}
