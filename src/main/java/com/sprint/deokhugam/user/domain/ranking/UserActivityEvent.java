package com.sprint.deokhugam.user.domain.ranking;

import java.time.Instant;
import java.util.UUID;

// 행위자와 작성자의 활동 지표를 대상 사용자별 이벤트로 전달한다.
public record UserActivityEvent(
    String action,
    String role,
    UUID targetUserId,
    UUID reviewId,
    UUID actorId,
    Instant reviewCreatedAt,
    Instant occurredAt) {

  public static final String LIKE_ADDED = "LIKE_ADDED";
  public static final String LIKE_REMOVED = "LIKE_REMOVED";
  public static final String COMMENT_ADDED = "COMMENT_ADDED";
  public static final String ACTOR = "ACTOR";
  public static final String AUTHOR = "AUTHOR";

  public static UserActivityEvent ofActor(
      String action, UUID actorId, UUID reviewId, Instant reviewCreatedAt, Instant occurredAt) {
    return new UserActivityEvent(
        action, ACTOR, actorId, reviewId, actorId, reviewCreatedAt, occurredAt);
  }

  public static UserActivityEvent ofAuthor(
      String action,
      UUID authorId,
      UUID actorId,
      UUID reviewId,
      Instant reviewCreatedAt,
      Instant occurredAt) {
    return new UserActivityEvent(
        action, AUTHOR, authorId, reviewId, actorId, reviewCreatedAt, occurredAt);
  }
}
