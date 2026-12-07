package com.sprint.deokhugam.common.lock;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

final class LockTransactions {

  private LockTransactions() {}

  // 락 실행기마다 커밋 시점을 직접 정해야 해서 항상 새 트랜잭션을 연다
  static TransactionTemplate requiresNew(PlatformTransactionManager transactionManager) {
    TransactionTemplate template = new TransactionTemplate(transactionManager);
    template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    return template;
  }
}
