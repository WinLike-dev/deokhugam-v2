package com.sprint.deokhugam.review.application;

import com.sprint.deokhugam.book.application.provided.command.BookReviewStatsCommand;
import com.sprint.deokhugam.book.application.provided.query.BookFinder;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.comment.application.provided.CommentUseCase;
import com.sprint.deokhugam.common.cache.CacheInvalidation;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.cache.CacheTransactions;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.common.lock.LockContext;
import com.sprint.deokhugam.common.lock.LockResource;
import com.sprint.deokhugam.common.lock.LockTemplate;
import com.sprint.deokhugam.common.outbox.DomainEventPublisher;
import com.sprint.deokhugam.common.outbox.EventTopics;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.common.search.SearchCursor;
import com.sprint.deokhugam.notification.domain.NotifyEvent;
import com.sprint.deokhugam.review.application.dto.req.CreateReviewCommand;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.ReviewLikeResponse;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import com.sprint.deokhugam.review.application.required.ReviewLikeQueryPort;
import com.sprint.deokhugam.review.application.required.ReviewLikeRepositoryPort;
import com.sprint.deokhugam.review.application.required.ReviewQueryPort;
import com.sprint.deokhugam.review.application.required.ReviewRepositoryPort;
import com.sprint.deokhugam.review.application.required.ReviewSearchPort;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.ReviewEvent;
import com.sprint.deokhugam.review.domain.ReviewLike;
import com.sprint.deokhugam.review.domain.exception.ReviewErrorCode;
import com.sprint.deokhugam.user.application.provided.query.UserFinder;
import com.sprint.deokhugam.user.domain.Role;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.ranking.UserActivityEvent;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// api 전용 어플리케이션 서비스
// 리뷰 작성·수정·삭제와 좋아요는 LockTemplate이 트랜잭션을 연다. 락 대기 중에는 DB 커넥션을 잡지 않게 하려는 것
@Service
@RequiredArgsConstructor
@Slf4j
public class ReviewApplicationService implements ReviewUseCase {

  private final ReviewLikeQueryPort reviewLikeQueryPort;
  private final ReviewLikeRepositoryPort reviewLikeRepositoryPort;
  private final ReviewQueryPort reviewQueryPort;
  private final ReviewRepositoryPort reviewRepositoryPort;
  private final ReviewSearchPort reviewSearchPort;
  private final CacheTransactions cacheTransactions;
  private final CacheInvalidation cacheInvalidation;

  private final CommentUseCase commentUseCase;
  private final BookReviewStatsCommand bookReviewStatsCommand;
  private final BookFinder bookFinder;
  private final UserFinder userFinder;

  private final DomainEventPublisher eventPublisher;
  private final LockTemplate lockTemplate;

  @Override
  public ReviewResponse createReview(CreateReviewCommand command) {
    return lockTemplate.execute(
        LockResource.BOOK_RATING,
        command.bookId(),
        lock -> {
          User user = userFinder.findByIdOrThrow(command.userId());
          lock.lockRow(() -> bookFinder.findByIdForUpdate(command.bookId()));
          Book book = bookFinder.findById(command.bookId());

          if (reviewRepositoryPort.existsByUserIdAndBookId(user.getId(), book.getId())) {
            throw new BusinessException(ReviewErrorCode.ALREADY_EXISTS);
          }

          // 검사와 INSERT 사이에 끼어든 요청은 활성 리뷰 부분 유니크 인덱스가 막는다
          Review saved =
              reviewRepositoryPort.save(
                  Review.create(command.rating(), command.content(), user, book));
          bookReviewStatsCommand.addReview(book, saved.getRating());
          publishReview(ReviewEvent.created(saved.getId()));

          return ReviewResponse.of(saved, false);
        });
  }

  @Override
  @Transactional(readOnly = true)
  public ReviewResponse getReviewDetail(UUID reviewId, UUID requestUserId) {
    Review review = reviewQueryPort.getByIdOrThrow(reviewId);
    boolean likedByMe =
        requestUserId != null && reviewLikeQueryPort.isLikedBy(reviewId, requestUserId);

    return ReviewResponse.of(review, likedByMe);
  }

  @Override
  public ReviewResponse updateReview(UUID userId, UUID reviewId, String newContent, int newRating) {
    UUID bookId = bookIdOf(reviewId);
    return lockTemplate.execute(
        LockResource.BOOK_RATING,
        bookId,
        lock -> {
          userFinder.findByIdOrThrow(userId);
          Review review = lockBookThenReview(lock, bookId, reviewId);

          if (!review.verifyReviewUpdate(userId)) {
            throw new BusinessException(ReviewErrorCode.FORBIDDEN);
          }

          int oldRating = review.getRating();
          review.updateContentAndRating(newContent, newRating);
          bookReviewStatsCommand.changeReviewRating(review.getBook(), oldRating, newRating);
          publishReview(ReviewEvent.updated(review.getId()));

          boolean likedByMe = reviewLikeQueryPort.isLikedBy(reviewId, userId);

          return ReviewResponse.of(review, likedByMe);
        });
  }

  @Override
  public CursorPageResponse<ReviewResponse> searchReviewsByPagination(
      ReviewSearchCondition condition, UUID requestUserId) {
    // ES 호출 전에 입력을 검증한다. 잘못된 요청이 회로 실패로 잡히지 않게 하려는 것
    validate(condition);
    CursorPageResponse<ReviewResponse> page = reviewSearchPort.search(condition);
    if (requestUserId == null || page.content().isEmpty()) {
      return page;
    }

    // 좋아요 조회는 회로 밖에서 따로 읽는다. DB 지연이 ES 실패로 집계되지 않게 하려는 것
    List<UUID> reviewIds = page.content().stream().map(ReviewResponse::id).toList();
    Set<UUID> likedIds =
        Set.copyOf(
            cacheTransactions.read(
                () -> reviewLikeQueryPort.findReviewLikeIdsByRequestId(reviewIds, requestUserId)));
    List<ReviewResponse> content =
        page.content().stream()
            .map(review -> likedIds.contains(review.id()) ? liked(review) : review)
            .toList();
    return new CursorPageResponse<>(
        content,
        page.nextCursor(),
        page.nextAfter(),
        page.size(),
        page.totalElements(),
        page.hasNext());
  }

  private ReviewResponse liked(ReviewResponse review) {
    return new ReviewResponse(
        review.id(),
        review.bookId(),
        review.bookTitle(),
        review.bookThumbnailUrl(),
        review.userId(),
        review.userNickname(),
        review.content(),
        review.rating(),
        review.likeCount(),
        review.commentCount(),
        true,
        review.createdAt(),
        review.updatedAt());
  }

  // 자기 리뷰에도 좋아요 표시 가능
  // 이벤트는 전달 모드에 따라 아웃박스에 적재되거나 커밋 뒤 리스너가 처리한다
  @Override
  public ReviewLikeResponse toggleLike(UUID reviewId, UUID requestUserId) {
    return lockTemplate.execute(
        LockResource.REVIEW_LIKE,
        reviewId,
        lock -> {
          User user = userFinder.findByIdOrThrow(requestUserId);
          Review review =
              lock.load(
                  () -> reviewRepositoryPort.getByIdForUpdateOrThrow(reviewId),
                  () -> reviewRepositoryPort.getByIdOrThrow(reviewId));

          Optional<ReviewLike> foundReviewLike =
              reviewLikeRepositoryPort.getByUserIdAndReviewId(requestUserId, reviewId);

          ReviewLike existing = foundReviewLike.orElse(null);
          boolean liked = existing == null || !existing.isLiked();
          // 취소는 변경 감지로 갱신되기 전의 활성화 시각을 사용한다
          Instant previousActivation =
              liked
                  ? null
                  : Objects.requireNonNullElse(existing.getUpdatedAt(), existing.getCreatedAt());

          // 좋아요 행을 쓰기 전에 리뷰부터 갱신한다. 낙관적 전략은 읽은 버전이 바뀌면 다시 시도한다
          Long expectedVersion = lock.optimisticRetry() ? review.getVersion() : null;
          boolean updated =
              liked
                  ? reviewRepositoryPort.increaseLikeCount(reviewId, expectedVersion)
                  : reviewRepositoryPort.decreaseLikeCount(reviewId, expectedVersion);
          if (!updated) {
            if (lock.optimisticRetry()) {
              throw new OptimisticLockingFailureException("리뷰 버전 충돌. reviewId=" + reviewId);
            }
            throw new BusinessException(ReviewErrorCode.NOT_FOUND);
          }

          Instant activityAt = liked ? Instant.now() : previousActivation;
          ReviewLike reviewLike = toggleOrCreateReviewLike(foundReviewLike, review, user);
          UUID authorId = review.getUser().getId();
          publishReview(ReviewEvent.statsUpdated(reviewId));

          String action = liked ? UserActivityEvent.LIKE_ADDED : UserActivityEvent.LIKE_REMOVED;
          publishActivity(
              UserActivityEvent.ofActor(
                  action, user.getId(), reviewId, review.getCreatedAt(), activityAt));
          publishActivity(
              UserActivityEvent.ofAuthor(
                  action, authorId, user.getId(), reviewId, review.getCreatedAt(), activityAt));

          if (reviewLike.isLiked()) {
            publishNotification(NotifyEvent.like(reviewId, authorId, user.getNickname()), authorId);
          }

          return ReviewLikeResponse.from(reviewLike);
        });
  }

  @Override
  public void softDeleteReview(UUID reviewId, UUID requestUserId) {
    UUID bookId = bookIdOf(reviewId);
    lockTemplate.execute(
        LockResource.BOOK_RATING,
        bookId,
        lock -> {
          userFinder.findByIdOrThrow(requestUserId);
          Review review = lockBookThenReview(lock, bookId, reviewId);

          if (!review.verifyReviewUpdate(requestUserId)) {
            throw new BusinessException(ReviewErrorCode.FORBIDDEN);
          }

          review.softDelete();
          // 논리 삭제된 리뷰는 도서 집계에서 뺀다 (#42)
          bookReviewStatsCommand.removeReview(review.getBook(), review.getRating());
          cacheInvalidation.evictAll(CacheRegion.POPULAR_REVIEWS);
          publishReview(ReviewEvent.softDeleted(reviewId));
          return null;
        });
  }

  /*
   리뷰 단일 삭제 ( 스웨거 문서 엔드포인트 용도 )
   연관 - 해당 리뷰 좋아요 + 댓글
  */
  @Override
  public void hardDeleteReview(UUID reviewId, UUID requestUserId) {
    UUID bookId = bookIdOf(reviewId);
    lockTemplate.execute(
        LockResource.BOOK_RATING,
        bookId,
        lock -> {
          User requester = userFinder.findByIdOrThrow(requestUserId);
          // 리뷰 집계와 하위 행을 정리하기 전에 도서 → 리뷰 순서로 잠근다
          bookFinder.findByIdForUpdate(bookId);
          Review review =
              reviewRepositoryPort
                  .getByIdIncludingDeletedForUpdate(reviewId)
                  .orElseThrow(() -> new BusinessException(ReviewErrorCode.NOT_FOUND));

          if (requester.getRole() != Role.ADMIN
              && !review.getUser().getId().equals(requestUserId)) {
            throw new BusinessException(ReviewErrorCode.FORBIDDEN);
          }

          commentUseCase.deleteCommentsByReviews(List.of(reviewId));
          reviewLikeRepositoryPort.deleteAllByReviewId(reviewId);

          // 논리 삭제를 거친 리뷰는 이미 집계에서 빠져 있다
          if (!review.isDeleted()) {
            bookReviewStatsCommand.removeReview(review.getBook(), review.getRating());
          }

          reviewRepositoryPort.delete(review);
          cacheInvalidation.evictAll(CacheRegion.POPULAR_REVIEWS);
          publishReview(ReviewEvent.hardDeleted(reviewId));
          return null;
        });
  }

  // 락 키를 정하려고 트랜잭션 밖에서 도서 ID만 먼저 읽는다. 리뷰의 도서는 바뀌지 않는다
  private UUID bookIdOf(UUID reviewId) {
    return reviewRepositoryPort
        .findBookIdById(reviewId)
        .orElseThrow(() -> new BusinessException(ReviewErrorCode.NOT_FOUND));
  }

  // 도서 → 리뷰 순서로 잠가 리뷰 행 락만 거는 좋아요·댓글과 교착되지 않게 한다
  private Review lockBookThenReview(LockContext lock, UUID bookId, UUID reviewId) {
    lock.lockRow(() -> bookFinder.findByIdForUpdate(bookId));
    return lock.rowLock()
        ? reviewRepositoryPort.getByIdForUpdateOrThrow(reviewId)
        : reviewRepositoryPort.getByIdOrThrow(reviewId);
  }

  private ReviewLike toggleOrCreateReviewLike(
      Optional<ReviewLike> foundReviewLike, Review review, User user) {
    ReviewLike reviewLike;
    if (foundReviewLike.isPresent()) {
      reviewLike = foundReviewLike.get();
      reviewLike.toggle();
    } else {
      reviewLike = ReviewLike.init(review, user);
      reviewLikeRepositoryPort.save(reviewLike);
    }
    return reviewLike;
  }

  // orderBy·direction·limit·커서 쌍과 커서 형식을 ES 호출 전에 확인한다
  private void validate(ReviewSearchCondition condition) {
    String orderBy = condition.orderBy() == null ? "createdAt" : condition.orderBy();
    if (!Set.of("createdAt", "rating", "relevance").contains(orderBy)) {
      throw invalid("orderBy=" + condition.orderBy());
    }

    String direction = condition.direction() == null ? "DESC" : condition.direction();
    if (!"ASC".equalsIgnoreCase(direction) && !"DESC".equalsIgnoreCase(direction)) {
      throw invalid("direction=" + condition.direction());
    }

    if (condition.limit() < 1 || condition.limit() > 100) {
      throw invalid("limit=" + condition.limit());
    }

    if ((condition.cursor() == null) != (condition.after() == null)) {
      throw invalid("cursor와 after는 함께 보내야 합니다.");
    }

    if (condition.cursor() == null) {
      return;
    }
    SearchCursor.epochNanos(condition.after());
    String value = SearchCursor.decode(condition.cursor()).value();
    try {
      switch (orderBy) {
        case "createdAt" -> SearchCursor.epochNanos(Instant.parse(value));
        case "rating" -> Integer.parseInt(value);
        case "relevance" -> SearchCursor.score(value);
        default -> throw invalid("orderBy=" + orderBy);
      }
    } catch (NumberFormatException | DateTimeParseException e) {
      throw invalid("cursor=" + condition.cursor());
    }
  }

  private BusinessException invalid(String message) {
    return new BusinessException(CommonErrorCode.INVALID_INPUT, message);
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
