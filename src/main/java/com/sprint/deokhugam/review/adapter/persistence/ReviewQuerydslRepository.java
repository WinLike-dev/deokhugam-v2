package com.sprint.deokhugam.review.adapter.persistence;

import static com.sprint.deokhugam.book.domain.QBook.book;
import static com.sprint.deokhugam.review.domain.QReview.review;

import com.querydsl.core.types.Expression;
import com.querydsl.core.types.Order;
import com.querydsl.core.types.OrderSpecifier;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.core.types.dsl.CaseBuilder;
import com.querydsl.core.types.dsl.Expressions;
import com.querydsl.jpa.impl.JPAQueryFactory;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.common.search.SearchCursor;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.BookReviewStatsResponse;
import com.sprint.deokhugam.review.application.provided.query.ReviewAggregationRange;
import com.sprint.deokhugam.review.domain.Review;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@RequiredArgsConstructor
@Repository
public class ReviewQuerydslRepository {
  private static final String ORDER_BY_RATING = "rating";
  private static final String ORDER_BY_CREATED_AT = "createdAt";
  private static final String ORDER_BY_RELEVANCE = "relevance";

  private final JPAQueryFactory queryFactory;

  public List<Review> search(ReviewSearchCondition condition) {
    return queryFactory
        .selectFrom(review)
        .join(review.book)
        .fetchJoin()
        .join(review.user)
        .fetchJoin()
        .where(
            review.deletedAt.isNull(),
            keywordCondition(condition.keyword()),
            userIdCondition(condition.userId()),
            bookIdCondition(condition.bookId()),
            cursorCondition(
                condition.cursor(), condition.after(), condition.orderBy(), condition.direction()))
        .orderBy(orderSpecifiers(condition.orderBy(), condition.direction()))
        .limit(condition.limit() + 1L)
        .fetch();
  }

  public long count(ReviewSearchCondition condition) {
    Long count =
        queryFactory
            .select(review.count())
            .from(review)
            .where(
                review.deletedAt.isNull(),
                keywordCondition(condition.keyword()),
                userIdCondition(condition.userId()),
                bookIdCondition(condition.bookId()))
            .fetchOne();
    return count == null ? 0L : count;
  }

  public long deleteAllByIds(List<UUID> reviewIds) {
    return queryFactory.delete(review).where(review.id.in(reviewIds)).execute();
  }

  public List<BookReviewStatsResponse> aggregateByBook(ReviewAggregationRange range) {
    if (range == null) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT);
    }
    return queryFactory
        .select(
            Projections.constructor(
                BookReviewStatsResponse.class, book, review.id.count(), review.rating.avg()))
        .from(review)
        .join(review.book, book)
        .where(review.deletedAt.isNull(), book.deletedAt.isNull(), createdInRange(range))
        .groupBy(book)
        .fetch();
  }

  public boolean increaseLikeCount(UUID reviewId, Long expectedVersion) {
    return changeLikeCount(reviewId, expectedVersion, review.likeCount.add(1));
  }

  public boolean decreaseLikeCount(UUID reviewId, Long expectedVersion) {
    return changeLikeCount(
        reviewId,
        expectedVersion,
        new CaseBuilder()
            .when(review.likeCount.gt(0))
            .then(review.likeCount.subtract(1))
            .otherwise(0));
  }

  private boolean changeLikeCount(UUID reviewId, Long expectedVersion, Expression<Integer> count) {
    return queryFactory
            .update(review)
            .set(review.likeCount, count)
            .set(review.version, review.version.add(1))
            .set(review.updatedAt, Instant.now())
            .where(
                review.id.eq(reviewId),
                review.deletedAt.isNull(),
                expectedVersion == null ? null : review.version.eq(expectedVersion))
            .execute()
        == 1;
  }

  public void increaseCommentCount(UUID reviewId) {
    queryFactory
        .update(review)
        .set(review.commentCount, review.commentCount.add(1))
        .where(review.id.eq(reviewId), review.deletedAt.isNull())
        .execute();
  }

  public void decreaseCommentCount(UUID reviewId) {
    queryFactory
        .update(review)
        .set(review.commentCount, review.commentCount.subtract(1))
        .where(review.id.eq(reviewId), review.deletedAt.isNull(), review.commentCount.gt(0))
        .execute();
  }

  private BooleanExpression createdInRange(ReviewAggregationRange range) {
    return switch (range) {
      case ReviewAggregationRange.Between r ->
          review.createdAt.goe(r.startAt()).and(review.createdAt.lt(r.endAt()));
      case ReviewAggregationRange.AllTime ignored -> null;
    };
  }

  /*
     like -> eq : equals  contains -> contains
     결과 :   like 검색조건   like %{검색 조건}%

     SELECT * FROM reviews
      WHERE deleted_at IS NULL
        AND ( ---------- 커서 컨디션
          (rating, created_at) < (4, '날짜')
        )
      ORDER BY rating/생성일 디렉션, rating/생성일 디렉션
      LIMIT 사이즈 + 1;
  */
  private BooleanExpression keywordCondition(String keyword) {
    if (keyword == null || keyword.isBlank()) return null;

    String value = keyword.strip();
    return review
        .user
        .nickname
        .containsIgnoreCase(value)
        .or(review.content.containsIgnoreCase(value))
        .or(review.book.title.containsIgnoreCase(value));
  }

  private BooleanExpression userIdCondition(UUID userId) {
    return userId == null ? null : review.user.id.eq(userId);
  }

  private BooleanExpression bookIdCondition(UUID bookId) {
    return bookId == null ? null : review.book.id.eq(bookId);
  }

  // 정렬 조건 - 기본값 생성일 / 내림차순
  private OrderSpecifier<?>[] orderSpecifiers(String conditionOrderBy, String conditionDirection) {
    String orderBy =
        conditionOrderBy == null ? ORDER_BY_CREATED_AT : conditionOrderBy; // 기본 정렬 조건 - 생성일

    Order direction = sortDirection(conditionDirection);
    OrderSpecifier<?> createdAtOrder = new OrderSpecifier<>(direction, review.createdAt);
    OrderSpecifier<?> ratingOrder = new OrderSpecifier<>(direction, review.rating);

    return switch (orderBy) {
      case ORDER_BY_CREATED_AT -> new OrderSpecifier<?>[] {createdAtOrder};
      case ORDER_BY_RATING -> new OrderSpecifier<?>[] {ratingOrder, createdAtOrder};
      // QueryDSL에는 점수가 없어서 관련도 정렬은 생성일 정렬로 대체한다
      case ORDER_BY_RELEVANCE -> new OrderSpecifier<?>[] {createdAtOrder};
      default ->
          throw new BusinessException(
              CommonErrorCode.INVALID_INPUT, "잘못된 정렬조건 = " + conditionOrderBy);
    };
  }

  private Order sortDirection(String direction) {
    if (direction == null) return Order.DESC; // 내림차순 기본값

    return switch (direction.toUpperCase(Locale.ROOT)) {
      case "ASC" -> Order.ASC;
      case "DESC" -> Order.DESC;
      default ->
          throw new BusinessException(CommonErrorCode.INVALID_INPUT, "잘못된 정렬방향 = " + direction);
    };
  }

  private BooleanExpression cursorCondition(
      String cursor, Instant after, String orderBy, String direction) {
    if (cursor == null && after == null) return null; // 최초엔 널

    if (cursor == null || after == null) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT, "cursor와 after를 함께 입력하세요");
    }

    boolean asc = sortDirection(direction) == Order.ASC;
    // ES가 내려준 커서로 대체 조회할 때도 정렬값만 꺼내 쓴다
    String value = SearchCursor.decode(cursor).value();

    // relevance 커서는 점수 문자열이라서 createdAt을 이어 가는 after만 쓴다
    if (ORDER_BY_RELEVANCE.equals(orderBy)) {
      return asc ? review.createdAt.gt(after) : review.createdAt.lt(after);
    }

    // 평점 기준으로 정렬되어 있을 경우
    if (ORDER_BY_RATING.equals(orderBy)) {
      int lastRating = Integer.parseInt(value);
      // OR로 풀어 쓰면 idx_reviews_rating_created_at_id를 범위로 타지 못해서 행 비교로 쓴다
      String rowCompare = asc ? "({0}, {1}) > ({2}, {3})" : "({0}, {1}) < ({2}, {3})";
      return Expressions.booleanTemplate(
          rowCompare, review.rating, review.createdAt, lastRating, after);
    }

    // 생성일 기준으로 정렬되어 있을 경우 - 애프터 필요없음
    Instant lastCreatedAt = Instant.parse(value);
    return asc ? review.createdAt.gt(lastCreatedAt) : review.createdAt.lt(lastCreatedAt);
  }
}
