package com.sprint.deokhugam.book.application;

import com.sprint.deokhugam.book.application.dto.BookDto;
import com.sprint.deokhugam.book.application.dto.BookUpdateRequest;
import com.sprint.deokhugam.book.application.required.BookRepositoryPort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.book.domain.BookEvent;
import com.sprint.deokhugam.book.domain.ThumbnailDeleteEvent;
import com.sprint.deokhugam.book.domain.exception.BookErrorCode;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.outbox.DomainEventPublisher;
import com.sprint.deokhugam.common.outbox.EventTopics;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@RequiredArgsConstructor
public class BookUpdater {

  private final BookRepositoryPort bookRepositoryPort;
  private final DomainEventPublisher eventPublisher;

  // newThumbnailUrl이 null이면 썸네일은 그대로 둔다
  public BookDto update(UUID bookId, BookUpdateRequest request, String newThumbnailUrl) {
    Book book =
        bookRepositoryPort
            .findActiveById(bookId)
            .orElseThrow(() -> new BusinessException(BookErrorCode.NOT_FOUND, "bookId=" + bookId));

    // 트랜잭션이 끝날 때 JPA가 바뀐 값을 알아서 UPDATE 한다 (변경 감지). save()를 따로 부르지 않는다
    book.update(
        request.title(),
        request.author(),
        request.description(),
        request.publisher(),
        request.publishedDate());
    if (newThumbnailUrl != null) {
      String previousUrl = book.getThumbnailUrl();
      book.changeThumbnailUrl(newThumbnailUrl);
      if (previousUrl != null) {
        // 이전 파일은 커밋 뒤 StorageCleanup이 지운다. 롤백되면 버려져 이전 파일이 남는다
        publishThumbnailDelete(ThumbnailKeys.keyOf(previousUrl));
      }
    }
    publishBook(BookEvent.updated(bookId));
    return BookDto.from(book);
  }

  private void publishBook(BookEvent event) {
    String id = event.bookId().toString();
    eventPublisher.publish(EventTopics.BOOK, id, event.eventType(), "book", id, event);
  }

  private void publishThumbnailDelete(String objectKey) {
    ThumbnailDeleteEvent event = new ThumbnailDeleteEvent(objectKey);
    eventPublisher.publish(
        EventTopics.STORAGE, objectKey, "STORAGE_THUMBNAIL_DELETE", "book", objectKey, event);
  }
}
