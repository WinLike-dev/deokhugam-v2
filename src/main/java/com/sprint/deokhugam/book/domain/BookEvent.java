package com.sprint.deokhugam.book.domain;

import java.util.UUID;

// 도서 생성·수정·삭제와 리뷰 통계 변경을 전달한다.
public record BookEvent(String eventType, UUID bookId) {

  public static final String CREATED = "BOOK_CREATED";
  public static final String UPDATED = "BOOK_UPDATED";
  public static final String STATS_UPDATED = "BOOK_STATS_UPDATED";
  public static final String SOFT_DELETED = "BOOK_SOFT_DELETED";
  public static final String HARD_DELETED = "BOOK_HARD_DELETED";

  public static BookEvent created(UUID bookId) {
    return new BookEvent(CREATED, bookId);
  }

  public static BookEvent updated(UUID bookId) {
    return new BookEvent(UPDATED, bookId);
  }

  public static BookEvent statsUpdated(UUID bookId) {
    return new BookEvent(STATS_UPDATED, bookId);
  }

  public static BookEvent softDeleted(UUID bookId) {
    return new BookEvent(SOFT_DELETED, bookId);
  }

  public static BookEvent hardDeleted(UUID bookId) {
    return new BookEvent(HARD_DELETED, bookId);
  }

  public boolean deleted() {
    return SOFT_DELETED.equals(eventType) || HARD_DELETED.equals(eventType);
  }
}
