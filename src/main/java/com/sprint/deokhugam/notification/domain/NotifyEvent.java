package com.sprint.deokhugam.notification.domain;

import com.sprint.deokhugam.common.ranking.RankingPeriod;
import java.util.UUID;

public sealed interface NotifyEvent
    permits NotifyEvent.Like, NotifyEvent.Comment, NotifyEvent.Ranked {

  String LIKE = "NOTIFICATION_LIKE";
  String COMMENT = "NOTIFICATION_COMMENT";
  String RANKED = "NOTIFICATION_RANKED";

  UUID reviewId();

  // 아웃박스 이벤트 타입. 소비자가 헤더로 종류를 구분한다
  String eventType();

  static NotifyEvent like(UUID reviewId, UUID userId, String actorName) {
    return new Like(reviewId, userId, actorName);
  }

  static NotifyEvent comment(UUID reviewId, UUID userId, String actorName) {
    return new Comment(reviewId, userId, actorName);
  }

  static NotifyEvent ranked(UUID reviewId, RankingPeriod period, long rank) {
    return new Ranked(reviewId, period, rank);
  }

  record Ranked(UUID reviewId, RankingPeriod period, long rank) implements NotifyEvent {
    @Override
    public String eventType() {
      return RANKED;
    }
  }

  record Like(UUID reviewId, UUID userId, String actorName) implements NotifyEvent {
    @Override
    public String eventType() {
      return LIKE;
    }
  }

  record Comment(UUID reviewId, UUID userId, String actorName) implements NotifyEvent {
    @Override
    public String eventType() {
      return COMMENT;
    }
  }
}
