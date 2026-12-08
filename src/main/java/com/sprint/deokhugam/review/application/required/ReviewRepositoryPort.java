package com.sprint.deokhugam.review.application.required;

import com.sprint.deokhugam.review.domain.Review;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReviewRepositoryPort {
  // 바로 INSERT 한다. 같은 도서에 활성 리뷰가 이미 있으면 ALREADY_EXISTS
  Review save(Review review);

  Review getByIdOrThrow(UUID reviewId);

  Optional<Review> findActiveById(UUID reviewId);

  // ES 동기화용. book·user를 함께 읽어 지연 로딩 예외를 피한다
  Optional<Review> findActiveWithBookAndUserById(UUID reviewId);

  Review getByIdForUpdateOrThrow(UUID reviewId);

  Optional<Review> findByIdForUpdate(UUID reviewId);

  // 논리 삭제된 리뷰도 포함
  Optional<UUID> findBookIdById(UUID reviewId);

  Optional<Review> getByIdIncludingDeleted(UUID reviewId);

  void requireActiveById(UUID reviewId);

  boolean existsByUserIdAndBookId(UUID userId, UUID bookId);

  void delete(Review review);

  long deleteAllByIds(List<UUID> reviewIds);

  void decreaseLikeCountsByUserId(UUID userId);

  // 논리 삭제된 리뷰도 포함 (도서 물리 삭제용)
  List<UUID> getIdsByBookId(UUID bookId);

  List<UUID> getIdsByUserIdIncludingDeleted(UUID userId);

  void increaseCommentCount(UUID reviewId);

  void decreaseCommentCount(UUID reviewId);
}
