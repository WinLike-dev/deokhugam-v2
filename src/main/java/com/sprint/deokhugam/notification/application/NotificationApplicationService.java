package com.sprint.deokhugam.notification.application;

import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.notification.application.provided.command.NotificationCommand;
import com.sprint.deokhugam.review.application.provided.query.ReviewFinder;
import com.sprint.deokhugam.review.domain.Review;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class NotificationApplicationService {

  private final ReviewFinder reviewFinder;
  private final NotificationCommand notificationCommand;

  public void notifyComment(UUID reviewId, String actorName) {
    findNotificationTarget(reviewId)
        .ifPresent(
            review -> notificationCommand.createComment(review, review.getUser(), actorName));
  }

  public void notifyLike(UUID reviewId, String actorName) {
    findNotificationTarget(reviewId)
        .ifPresent(review -> notificationCommand.createLike(review, review.getUser(), actorName));
  }

  public void notifyRanked(UUID reviewId, RankingPeriod period, long rank) {
    findNotificationTarget(reviewId)
        .ifPresent(
            review -> notificationCommand.createRank(review, review.getUser(), period, rank));
  }

  private Optional<Review> findNotificationTarget(UUID reviewId) {
    return reviewFinder.findActiveById(reviewId).filter(review -> !review.getUser().isDeleted());
  }
}
