package com.sprint.deokhugam.user.adapter.event;

import com.sprint.deokhugam.user.application.provided.command.UserActivityCommand;
import com.sprint.deokhugam.user.domain.ranking.UserActivityEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// in-process 모드에서만 돈다. outbox-kafka 모드는 UserActivityKafkaConsumer가 처리한다
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.events", name = "delivery-mode", havingValue = "in-process")
public class ActivityEventListener {

  private final UserActivityCommand userActivityCommand;

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void handle(UserActivityEvent event) {
    userActivityCommand.apply(event);
  }
}
