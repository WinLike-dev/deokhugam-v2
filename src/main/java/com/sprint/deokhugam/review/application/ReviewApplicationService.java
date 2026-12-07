package com.sprint.deokhugam.review.application;

import com.sprint.deokhugam.book.application.provided.command.BookReviewStatsCommand;
import com.sprint.deokhugam.book.application.provided.query.BookFinder;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.comment.application.provided.CommentUseCase;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.lock.LockContext;
import com.sprint.deokhugam.common.lock.LockResource;
import com.sprint.deokhugam.common.lock.LockTemplate;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.notification.domain.NotifyEvent;
import com.sprint.deokhugam.review.application.dto.req.CreateReviewCommand;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.ReviewLikeResponse;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import com.sprint.deokhugam.review.application.required.ReviewLikeQueryPort;
import com.sprint.deokhugam.review.application.required.ReviewLikeRepositoryPort;
import com.sprint.deokhugam.review.application.required.ReviewQueryPort;
import com.sprint.deokhugam.review.application.required.ReviewRepositoryPort;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.ReviewLike;
import com.sprint.deokhugam.review.domain.exception.ReviewErrorCode;
import com.sprint.deokhugam.user.application.provided.query.UserFinder;
import com.sprint.deokhugam.user.domain.Role;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.ranking.ActivityEvent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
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

  private final CommentUseCase commentUseCase;
  private final BookReviewStatsCommand bookReviewStatsCommand;
  private final BookFinder bookFinder;
  private final UserFinder userFinder;

  private final ApplicationEventPublisher eventPublisher;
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

          boolean likedByMe = reviewLikeQueryPort.isLikedBy(reviewId, userId);

          return ReviewResponse.of(review, likedByMe);
        });
  }

  @Override
  @Transactional(readOnly = true)
  public CursorPageResponse<ReviewResponse> searchReviewsByPagination(
      ReviewSearchCondition condition, UUID requestUserId) {
    List<Review> reviewList = reviewQueryPort.search(condition);
    long totalElements = reviewQueryPort.count(condition);

    List<UUID> reviewIds = reviewList.stream().map(Review::getId).toList();

    List<UUID> likeIdsByRequestId =
        (requestUserId == null || reviewIds.isEmpty())
            ? List.of()
            : reviewLikeQueryPort.findReviewLikeIdsByRequestId(reviewIds, requestUserId);

    List<ReviewResponse> responses =
        reviewList.stream()
            .map(review -> ReviewResponse.of(review, likeIdsByRequestId.contains(review.getId())))
            .toList();

    return toCursorPage(responses, condition, totalElements);
  }

  // 자기 리뷰에도 좋아요 표시 가능
  // 이벤트는 LockTemplate이 연 트랜잭션이 커밋된 뒤 리스너가 처리한다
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

          ReviewLike reviewLike = toggleOrCreateReviewLike(foundReviewLike, review, user);

          // 알림 생성
          if (reviewLike.isLiked()) {
            eventPublisher.publishEvent(
                NotifyEvent.like(reviewId, review.getUser().getId(), user.getNickname()));

            eventPublisher.publishEvent(
                ActivityEvent.LikeAdded(
                    UUID.randomUUID(),
                    reviewId,
                    review.getUser().getId(),
                    user.getId(),
                    review.getCreatedAt(),
                    Instant.now()));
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
          // 알람 호출한다 - 미구현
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
          lock.lockRow(() -> bookFinder.findByIdForUpdate(bookId));
          Review review =
              reviewRepositoryPort
                  .getByIdIncludingDeleted(reviewId)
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
      boolean liked = reviewLike.toggle();

      if (liked) {
        review.increaseLikeCount();
      } else {
        review.decreaseLikeCount();
      }
    } else {
      reviewLike = ReviewLike.init(review, user);
      reviewLikeRepositoryPort.save(reviewLike);
      review.increaseLikeCount();
    }
    return reviewLike;
  }

  private CursorPageResponse<ReviewResponse> toCursorPage(
      List<ReviewResponse> responses, ReviewSearchCondition condition, long totalElements) {
    return CursorPageResponse.of(
        responses,
        condition.limit(),
        response -> "rating".equals(condition.orderBy()) ? response.rating() : response.createdAt(),
        ReviewResponse::createdAt,
        totalElements);
  }
}
