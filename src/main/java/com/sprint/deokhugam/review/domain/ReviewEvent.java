package com.sprint.deokhugam.review.domain;

import java.util.UUID;

// 리뷰 생성·수정·삭제와 반응 수 변경을 전달한다.
public record ReviewEvent(String eventType, UUID reviewId) {

  public static final String CREATED = "REVIEW_CREATED";
  public static final String UPDATED = "REVIEW_UPDATED";
  public static final String STATS_UPDATED = "REVIEW_STATS_UPDATED";
  public static final String SOFT_DELETED = "REVIEW_SOFT_DELETED";
  public static final String HARD_DELETED = "REVIEW_HARD_DELETED";

  public static ReviewEvent created(UUID reviewId) {
    return new ReviewEvent(CREATED, reviewId);
  }

  public static ReviewEvent updated(UUID reviewId) {
    return new ReviewEvent(UPDATED, reviewId);
  }

  public static ReviewEvent statsUpdated(UUID reviewId) {
    return new ReviewEvent(STATS_UPDATED, reviewId);
  }

  public static ReviewEvent softDeleted(UUID reviewId) {
    return new ReviewEvent(SOFT_DELETED, reviewId);
  }

  public static ReviewEvent hardDeleted(UUID reviewId) {
    return new ReviewEvent(HARD_DELETED, reviewId);
  }

  public boolean deleted() {
    return SOFT_DELETED.equals(eventType) || HARD_DELETED.equals(eventType);
  }
}
