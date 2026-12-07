package com.sprint.deokhugam.comment.application;

import com.sprint.deokhugam.comment.application.dto.CommentCreateRequest;
import com.sprint.deokhugam.comment.application.dto.CommentDto;
import com.sprint.deokhugam.comment.application.dto.CommentSearchCondition;
import com.sprint.deokhugam.comment.application.dto.CommentUpdateRequest;
import com.sprint.deokhugam.comment.application.provided.CommentUseCase;
import com.sprint.deokhugam.comment.application.provided.command.CommentCommand;
import com.sprint.deokhugam.comment.application.provided.query.CommentFinder;
import com.sprint.deokhugam.comment.application.required.CommentSearchPort;
import com.sprint.deokhugam.comment.domain.Comment;
import com.sprint.deokhugam.comment.domain.exception.CommentErrorCode;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.common.lock.LockMetrics;
import com.sprint.deokhugam.common.lock.LockResource;
import com.sprint.deokhugam.common.outbox.DomainEventPublisher;
import com.sprint.deokhugam.common.outbox.EventTopics;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.notification.domain.NotifyEvent;
import com.sprint.deokhugam.review.application.provided.command.ReviewCommand;
import com.sprint.deokhugam.review.application.provided.query.ReviewFinder;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.ReviewEvent;
import com.sprint.deokhugam.user.application.provided.query.UserFinder;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.ranking.UserActivityEvent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CommentApplicationService implements CommentUseCase {

  private final CommentCommand commentCommand;
  private final CommentFinder commentFinder;

  private final ReviewFinder reviewFinder;
  private final UserFinder userFinder;

  private final ReviewCommand reviewCommand;

  private final CommentSearchPort commentSearchPort;
  private final DomainEventPublisher eventPublisher;
  private final LockMetrics lockMetrics;

  @Override
  @Transactional
  public CommentDto create(CommentCreateRequest createRequest) {
    Review review = reviewFinder.getByIdForUpdateOrThrow(createRequest.reviewId());
    User user = userFinder.findByIdOrThrow(createRequest.userId());

    Comment comment = Comment.create(review, user, createRequest.content());
    Comment savedComment = commentCommand.createComment(comment);
    reviewCommand.increaseReviewCommentCount(review.getId());

    UUID authorId = review.getUser().getId();
    Instant now = Instant.now();

    publishReview(ReviewEvent.statsUpdated(review.getId()));
    publishNotification(
        NotifyEvent.comment(review.getId(), authorId, user.getNickname()), authorId);
    publishActivity(
        UserActivityEvent.ofActor(
            UserActivityEvent.COMMENT_ADDED,
            user.getId(),
            review.getId(),
            review.getCreatedAt(),
            now));
    publishActivity(
        UserActivityEvent.ofAuthor(
            UserActivityEvent.COMMENT_ADDED,
            authorId,
            user.getId(),
            review.getId(),
            review.getCreatedAt(),
            now));

    return CommentDto.from(savedComment);
  }

  @Override
  @Transactional
  public CommentDto update(UUID commentId, UUID requestUserId, CommentUpdateRequest updateRequest) {
    Comment comment = getVerifiedComment(commentId, requestUserId);
    Comment updatedComment = commentCommand.updateComment(comment.getId(), updateRequest);

    return CommentDto.from(updatedComment);
  }

  @Override
  @Transactional
  public void softDelete(UUID commentId, UUID userId) {
    Optional<Review> review = lockReviewOf(commentId);
    Comment comment = getVerifiedComment(commentId, userId);

    comment.softDelete();
    review.ifPresent(this::decreaseCommentCount);
  }

  @Override
  @Transactional
  public void hardDelete(UUID commentId, UUID userId) {
    hardDelete(commentId, userId, false);
  }

  @Override
  @Transactional
  public void hardDelete(UUID commentId, UUID userId, boolean isAdmin) {
    Optional<Review> review = lockReviewOf(commentId);
    // 논리 삭제된 댓글까지 찾는다
    Comment comment = commentFinder.findByIdIncludingDeleted(commentId);
    if (!isAdmin) {
      verifyWriter(comment, userId);
    }

    if (!comment.isDeleted()) {
      review.ifPresent(this::decreaseCommentCount);
    }

    commentCommand.hardDelete(comment.getId());
  }

  // 작성(create)과 같은 리뷰 행 락을 먼저 잡고 댓글을 읽어야 같은 댓글을 두 번 빼지 않는다
  // 리뷰가 논리 삭제됐으면 댓글 수를 관리하지 않으므로 빈 값
  private Optional<Review> lockReviewOf(UUID commentId) {
    UUID reviewId = commentFinder.getReviewIdIncludingDeleted(commentId);
    return lockMetrics.timeRowLock(
        LockResource.COMMENT_DELETE, () -> reviewFinder.findByIdForUpdate(reviewId));
  }

  private Comment getVerifiedComment(UUID commentId, UUID userId) {
    Comment comment = commentFinder.findById(commentId);
    verifyWriter(comment, userId);
    return comment;
  }

  private void verifyWriter(Comment comment, UUID userId) {
    if (!comment.isWrittenBy(userId)) {
      throw new BusinessException(CommentErrorCode.FORBIDDEN);
    }
  }

  private void decreaseCommentCount(Review review) {
    if (review.getCommentCount() > 0) {
      reviewCommand.decreaseReviewCommentCount(review.getId());
      publishReview(ReviewEvent.statsUpdated(review.getId()));
    }
  }

  @Override
  @Transactional
  public void deleteCommentsByUser(UUID userId) {
    if (userId == null) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT);
    }

    List<Comment> comments = commentFinder.findAllByUserId(userId);
    if (!comments.isEmpty()) {
      for (Comment comment : comments) {
        if (!comment.isDeleted()) {
          decreaseCommentCount(comment.getReview());
        }
      }

      commentCommand.deleteAllByUserId(userId);
    }
  }

  @Override
  @Transactional
  public void deleteCommentsByReviews(List<UUID> reviewIds) {
    if (reviewIds == null || reviewIds.isEmpty()) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT);
    }
    commentCommand.deleteAllByReviewIds(reviewIds);
  }

  @Override
  @Transactional(readOnly = true)
  public CursorPageResponse<CommentDto> searchCommentsByPagination(
      CommentSearchCondition condition) {
    reviewFinder.requireActiveById(condition.reviewId());

    List<Comment> commentList = commentSearchPort.search(condition);
    long totalElements = commentSearchPort.count(condition);

    List<CommentDto> responses = commentList.stream().map(CommentDto::from).toList();

    return toCursorPage(responses, condition, totalElements);
  }

  private CursorPageResponse<CommentDto> toCursorPage(
      List<CommentDto> responses, CommentSearchCondition condition, long totalElements) {
    return CursorPageResponse.of(
        responses, condition.limit(), CommentDto::createdAt, CommentDto::createdAt, totalElements);
  }

  private void publishReview(ReviewEvent event) {
    String id = event.reviewId().toString();
    eventPublisher.publish(EventTopics.REVIEW, id, event.eventType(), "review", id, event);
  }

  private void publishNotification(NotifyEvent event, UUID recipientId) {
    eventPublisher.publish(
        EventTopics.NOTIFICATION,
        recipientId.toString(),
        event.eventType(),
        "review",
        event.reviewId().toString(),
        event);
  }

  private void publishActivity(UserActivityEvent event) {
    String id = event.targetUserId().toString();
    eventPublisher.publish(EventTopics.USER_ACTIVITY, id, "USER_ACTIVITY", "user", id, event);
  }
}
