package com.sprint.deokhugam.book.application;

import com.sprint.deokhugam.book.application.required.ThumbnailStoragePort;
import com.sprint.deokhugam.book.domain.ThumbnailDeleteEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// S3 파일은 롤백이 안 되니 DB 트랜잭션 결과를 본 뒤에 지운다. 삭제 실패는 포트가 로그만 남긴다
// in-process 모드에서만 돈다. outbox-kafka 모드는 StorageCleanupKafkaConsumer가 처리한다
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.events", name = "delivery-mode", havingValue = "in-process")
public class ThumbnailCleanupListener {

  private final ThumbnailStoragePort thumbnailStoragePort;

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void handle(ThumbnailDeleteEvent event) {
    if (event.objectKey() != null) {
      thumbnailStoragePort.delete(event.objectKey());
    }
  }
}
