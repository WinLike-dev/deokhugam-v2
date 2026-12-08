package com.sprint.deokhugam.review.adapter.persistence;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.BookReviewStatsResponse;
import com.sprint.deokhugam.review.application.provided.query.ReviewAggregationRange;
import com.sprint.deokhugam.review.application.required.ReviewQueryPort;
import com.sprint.deokhugam.review.application.required.ReviewRepositoryPort;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.exception.ReviewErrorCode;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;

/*
 구현체 분리 고려해보기
 - 포트를 막상 나눴지만 구현체는 합쳐져있음. 현재 리뷰/좋아요 함께 묶여있어서 클래스파일 너무 많아짐. 이대로 진행
*/
// r2dbc redis
@RequiredArgsConstructor
@Repository
public class ReviewRepositoryAdapter implements ReviewQueryPort, ReviewRepositoryPort {
  // reviews의 UNIQUE는 활성 리뷰 부분 인덱스(uk_reviews_user_book_active) 하나뿐이다
  private static final String UNIQUE_VIOLATION = "23505";

  private final ReviewJpaRepository reviewJpaRepository;
  private final ReviewQuerydslRepository reviewQuerydslRepository;

  @Override
  public Review save(Review review) {
    try {
      // 커밋까지 미루지 않고 INSERT를 보내 중복을 서비스 안에서 409로 바꾼다
      return reviewJpaRepository.saveAndFlush(review);
    } catch (DataIntegrityViolationException e) {
      if (e.getMostSpecificCause() instanceof SQLException sql
          && UNIQUE_VIOLATION.equals(sql.getSQLState())) {
        throw new BusinessException(ReviewErrorCode.ALREADY_EXISTS, e);
      }
      throw e;
    }
  }

  @Override
  public Review getByIdOrThrow(UUID reviewId) {
    return reviewJpaRepository.getByIdOrThrow(reviewId);
  }

  @Override
  public Optional<Review> findActiveById(UUID reviewId) {
    return reviewJpaRepository.findByIdAndDeletedAtIsNull(reviewId);
  }

  @Override
  public Optional<Review> findActiveWithBookAndUserById(UUID reviewId) {
    return reviewJpaRepository.findActiveWithBookAndUserById(reviewId);
  }

  @Override
  public Review getByIdForUpdateOrThrow(UUID reviewId) {
    return reviewJpaRepository.getByIdForUpdateOrThrow(reviewId);
  }

  @Override
  public Optional<Review> findByIdForUpdate(UUID reviewId) {
    return reviewJpaRepository.findByIdForUpdate(reviewId);
  }

  @Override
  public Optional<UUID> findBookIdById(UUID reviewId) {
    return reviewJpaRepository.findBookIdById(reviewId);
  }

  @Override
  public Optional<Review> getByIdIncludingDeleted(UUID reviewId) {
    return reviewJpaRepository.findById(reviewId);
  }

  @Override
  public Optional<Review> getByIdIncludingDeletedForUpdate(UUID reviewId) {
    return reviewJpaRepository.findByIdIncludingDeletedForUpdate(reviewId);
  }

  @Override
  public void requireActiveById(UUID reviewId) {
    reviewJpaRepository.requireActiveById(reviewId);
  }

  @Override
  public boolean existsByUserIdAndBookId(UUID userId, UUID bookId) {
    return reviewJpaRepository.existsActiveReview(userId, bookId);
  }

  @Override
  public void delete(Review review) {
    reviewJpaRepository.delete(review);
  }

  @Override
  public List<Review> search(ReviewSearchCondition condition) {
    return reviewQuerydslRepository.search(condition);
  }

  @Override
  public long count(ReviewSearchCondition condition) {
    return reviewQuerydslRepository.count(condition);
  }

  @Override
  public long deleteAllByIds(List<UUID> reviewIds) {
    return reviewQuerydslRepository.deleteAllByIds(reviewIds);
  }

  @Override
  public void decreaseLikeCountsByUserId(UUID userId) {
    reviewJpaRepository.decreaseLikeCountsByUserId(userId);
  }

  @Override
  public List<UUID> lockIdsByBookId(UUID bookId) {
    return reviewJpaRepository.lockIdsByBookId(bookId);
  }

  @Override
  public List<UUID> lockIdsByUserId(UUID userId) {
    return reviewJpaRepository.lockIdsByUserId(userId);
  }

  @Override
  public List<BookReviewStatsResponse> aggregateByBook(ReviewAggregationRange range) {
    return reviewQuerydslRepository.aggregateByBook(range);
  }

  @Override
  public void increaseCommentCount(UUID reviewId) {
    reviewQuerydslRepository.increaseCommentCount(reviewId);
  }

  @Override
  public void decreaseCommentCount(UUID reviewId) {
    reviewQuerydslRepository.decreaseCommentCount(reviewId);
  }

  @Override
  public boolean increaseLikeCount(UUID reviewId, Long expectedVersion) {
    return reviewQuerydslRepository.increaseLikeCount(reviewId, expectedVersion);
  }

  @Override
  public boolean decreaseLikeCount(UUID reviewId, Long expectedVersion) {
    return reviewQuerydslRepository.decreaseLikeCount(reviewId, expectedVersion);
  }
}
