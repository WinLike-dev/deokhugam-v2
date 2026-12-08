package com.sprint.deokhugam.review.adapter.persistence;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.exception.ReviewErrorCode;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

// 포트가 spring data jpa 에 의존하게 되니까 유연성이 떨어진다. 다른 구현체에서 다른 필드를 리턴하고 싶을 때 문제가 발생한다 - 안봐도됨
public interface ReviewJpaRepository extends JpaRepository<Review, UUID> {
  boolean existsByIdAndDeletedAtIsNull(UUID reviewId);

  Optional<Review> findByIdAndDeletedAtIsNull(UUID reviewId);

  @Query(
      """
      select r from Review r
      join fetch r.book
      join fetch r.user
      where r.id = :reviewId and r.deletedAt is null
      """)
  Optional<Review> findActiveWithBookAndUserById(@Param("reviewId") UUID reviewId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select r from Review r where r.id = :reviewId and r.deletedAt is null")
  Optional<Review> findByIdForUpdate(@Param("reviewId") UUID reviewId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select r from Review r where r.id = :reviewId")
  Optional<Review> findByIdIncludingDeletedForUpdate(@Param("reviewId") UUID reviewId);

  @Query(
      """
    select case when count(r) > 0 then true else false end
    from Review r
    where r.user.id = :userId
      and r.book.id = :bookId
      and r.deletedAt is null
    """)
  boolean existsActiveReview(UUID userId, UUID bookId);

  // 논리 삭제된 리뷰도 찾는다. 락을 걸기 전에 도서 ID만 필요할 때
  @Query("select r.book.id from Review r where r.id = :reviewId")
  Optional<UUID> findBookIdById(@Param("reviewId") UUID reviewId);

  @Query(
      value = "select id from reviews where book_id = :bookId order by id for update",
      nativeQuery = true)
  List<UUID> lockIdsByBookId(@Param("bookId") UUID bookId);

  @Query(
      value = "select id from reviews where user_id = :userId order by id for update",
      nativeQuery = true)
  List<UUID> lockIdsByUserId(@Param("userId") UUID userId);

  /*
   연관 서브쿼리 - from / 스칼라쿼리로 count 값 계산 / 벌크 업데이트
  */
  @Modifying
  @Query(
      value =
          """
          update reviews r
          set like_count = r.like_count - counts.cnt
          from (
            select rl.review_id, count(*) as cnt
            from review_likes rl
            where rl.user_id = :userId
              and rl.liked = true
            group by rl.review_id
          ) counts
          where r.id = counts.review_id
          """,
      nativeQuery = true)
  void decreaseLikeCountsByUserId(@Param("userId") UUID userId);

  default Review getByIdOrThrow(UUID reviewId) {
    return findByIdAndDeletedAtIsNull(reviewId)
        .orElseThrow(() -> new BusinessException(ReviewErrorCode.NOT_FOUND));
  }

  default Review getByIdForUpdateOrThrow(UUID reviewId) {
    return findByIdForUpdate(reviewId)
        .orElseThrow(() -> new BusinessException(ReviewErrorCode.NOT_FOUND));
  }

  default void requireActiveById(UUID reviewId) {
    if (!existsByIdAndDeletedAtIsNull(reviewId)) {
      throw new BusinessException(ReviewErrorCode.NOT_FOUND);
    }
  }
}
