package com.sprint.deokhugam.common.lock;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum LockResource {
  BOOK_RATING("book_rating", "lock:book-rating:"),
  REVIEW_LIKE("review_like", "lock:review-like:"),
  COMMENT_DELETE("comment_delete", "lock:comment-delete:");

  private final String tag;
  private final String keyPrefix;

  public String key(Object id) {
    return keyPrefix + id;
  }
}
