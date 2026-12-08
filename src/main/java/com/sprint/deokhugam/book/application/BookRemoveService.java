package com.sprint.deokhugam.book.application;

import com.sprint.deokhugam.book.application.provided.command.BookRemover;
import com.sprint.deokhugam.book.application.required.BookRepositoryPort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.book.domain.BookEvent;
import com.sprint.deokhugam.book.domain.ThumbnailDeleteEvent;
import com.sprint.deokhugam.book.domain.exception.BookErrorCode;
import com.sprint.deokhugam.common.cache.CacheInvalidation;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.outbox.DomainEventPublisher;
import com.sprint.deokhugam.common.outbox.EventTopics;
import com.sprint.deokhugam.review.application.ReviewCleanupUseCase;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@RequiredArgsConstructor
public class BookRemoveService implements BookRemover {

  private final BookRepositoryPort bookRepositoryPort;
  private final DomainEventPublisher eventPublisher;
  private final ReviewCleanupUseCase reviewCleanupUseCase;
  private final CacheInvalidation cacheInvalidation;

  @Override
  public void delete(UUID bookId) {
    Book book =
        bookRepositoryPort
            .findActiveById(bookId)
            .orElseThrow(() -> new BusinessException(BookErrorCode.NOT_FOUND, "bookId=" + bookId));
    // deletedAt만 찍는다. 변경 감지로 UPDATE 되고, 리뷰와 파일은 그대로 둔다
    book.softDelete();
    cacheInvalidation.evict(CacheRegion.BOOK_DETAIL, bookId.toString());
    cacheInvalidation.evictAll(CacheRegion.POPULAR_BOOKS);
    publishBook(BookEvent.softDeleted(bookId));
  }

  @Override
  public void hardDelete(UUID bookId) {
    Book book =
        bookRepositoryPort
            .findByIdForUpdate(bookId)
            .orElseThrow(() -> new BusinessException(BookErrorCode.NOT_FOUND, "bookId=" + bookId));

    // 리뷰 아래 데이터(좋아요, 댓글)는 리뷰 쪽이 책임진다. 리뷰가 없어도 그대로 부른다
    reviewCleanupUseCase.deleteReviewsWithRelatedDataByBook(book);

    // 행이 사라지기 전에 썸네일 키를 뽑아 둔다
    String thumbnailKey =
        book.getThumbnailUrl() == null ? null : ThumbnailKeys.keyOf(book.getThumbnailUrl());
    bookRepositoryPort.delete(book);
    cacheInvalidation.evict(CacheRegion.BOOK_DETAIL, bookId.toString());
    cacheInvalidation.evictAll(CacheRegion.POPULAR_BOOKS);
    publishBook(BookEvent.hardDeleted(bookId));
    // 파일은 커밋 뒤 StorageCleanup이 지운다. 키가 null이면 건너뛴다
    if (thumbnailKey != null) {
      publishThumbnailDelete(thumbnailKey);
    }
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
