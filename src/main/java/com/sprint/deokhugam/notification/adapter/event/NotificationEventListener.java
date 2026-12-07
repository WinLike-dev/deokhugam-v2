package com.sprint.deokhugam.notification.adapter.event;

import com.sprint.deokhugam.notification.application.NotificationApplicationService;
import com.sprint.deokhugam.notification.domain.NotifyEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// in-process 모드에서만 돈다. outbox-kafka 모드는 NotificationKafkaConsumer가 처리한다
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.events", name = "delivery-mode", havingValue = "in-process")
public class NotificationEventListener {

  private final NotificationApplicationService notificationApplicationService;

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void handle(NotifyEvent event) {
    switch (event) {
      case NotifyEvent.Comment e ->
          notificationApplicationService.notifyComment(e.reviewId(), e.actorName());
      case NotifyEvent.Like e ->
          notificationApplicationService.notifyLike(e.reviewId(), e.actorName());
      case NotifyEvent.Ranked e ->
          notificationApplicationService.notifyRanked(e.reviewId(), e.period(), e.rank());
    }
  }
}
