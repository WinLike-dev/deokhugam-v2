package com.sprint.deokhugam.dashboard.book.adapter.event;

import com.sprint.deokhugam.book.domain.BookEvent;
import com.sprint.deokhugam.dashboard.book.application.provided.command.PopularBookCommand;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

// in-process 모드에서만 돈다. outbox-kafka 모드는 PopularBookKafkaConsumer가 처리한다
@RequiredArgsConstructor
@Component
@ConditionalOnProperty(prefix = "app.events", name = "delivery-mode", havingValue = "in-process")
public class PopularBookCleanupListener {

  private final PopularBookCommand popularBookCommand;

  @EventListener
  public void handle(BookEvent event) {
    if (event.deleted()) {
      popularBookCommand.deletePopularBook(event.bookId());
    }
  }
}
