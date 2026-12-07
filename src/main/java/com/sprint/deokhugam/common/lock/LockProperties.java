package com.sprint.deokhugam.common.lock;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.lock")
public record LockProperties(
    LockStrategy bookRatingStrategy,
    LockStrategy reviewLikeStrategy,
    Optimistic optimistic,
    Redisson redisson) {

  // 댓글 삭제는 리뷰 행 락으로 고정한다
  public LockStrategy strategy(LockResource resource) {
    return switch (resource) {
      case BOOK_RATING -> bookRatingStrategy;
      case REVIEW_LIKE -> reviewLikeStrategy;
      case COMMENT_DELETE -> LockStrategy.PESSIMISTIC;
    };
  }

  public record Optimistic(int maxAttempts, Duration initialBackoff, Duration maxBackoff) {}

  // leaseTime이 음수면 Redisson watchdog이 락을 자동 연장한다
  public record Redisson(Duration waitTime, Duration leaseTime) {}
}
