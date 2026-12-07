package com.sprint.deokhugam.book.adapter.persistence;

import static com.sprint.deokhugam.book.domain.QBook.book;

import com.querydsl.core.types.OrderSpecifier;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.core.types.dsl.ComparableExpressionBase;
import com.querydsl.core.types.dsl.Expressions;
import com.querydsl.jpa.impl.JPAQueryFactory;
import com.sprint.deokhugam.book.application.dto.BookDto;
import com.sprint.deokhugam.book.application.dto.BookSearchCondition;
import com.sprint.deokhugam.book.application.dto.BookSortField;
import com.sprint.deokhugam.book.application.required.BookSearchPort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

// 도서 목록 검색 쿼리. 조건(키워드·커서·정렬)이 요청마다 달라서 Querydsl로 조립한다
@Repository
@RequiredArgsConstructor
public class BookSearchAdapter implements BookSearchPort {

  private final JPAQueryFactory queryFactory;

  @Override
  public List<Book> search(BookSearchCondition condition, int size) {
    // where()에 null을 넘기면 그 조건은 무시된다 → 키워드·커서가 없을 때 조건이 빠진다
    return queryFactory
        .selectFrom(book)
        .where(notDeleted(), matchesKeyword(condition.keyword()), afterCursor(condition))
        .orderBy(orderBy(condition))
        .limit(size)
        .fetch();
  }

  @Override
  public long countByKeyword(String keyword) {
    Long count =
        queryFactory
            .select(book.count())
            .from(book)
            .where(notDeleted(), matchesKeyword(keyword))
            .fetchOne();
    return count == null ? 0 : count;
  }

  // 목록·개수 조회를 한 읽기 트랜잭션으로 묶는다. ES 경로는 이 트랜잭션을 열지 않는다
  @Override
  @Transactional(readOnly = true)
  public CursorPageResponse<BookDto> searchPage(BookSearchCondition condition, int limit) {
    return BookSearchPort.super.searchPage(condition, limit);
  }

  // 논리 삭제 제외
  private BooleanExpression notDeleted() {
    return book.deletedAt.isNull();
  }

  // 제목·저자·ISBN 중 하나라도 키워드를 포함하면 통과 (LIKE '%키워드%', 대소문자 무시)
  // isbn은 Isbn 타입이라 그대로 LIKE를 걸면 Hibernate가 Isbn 값을 요구한다. 문자열로 캐스팅해서 비교한다
  private BooleanExpression matchesKeyword(String keyword) {
    if (keyword == null) {
      return null;
    }
    return book.title
        .containsIgnoreCase(keyword)
        .or(book.author.containsIgnoreCase(keyword))
        .or(Expressions.stringTemplate("cast({0} as string)", book.isbn).contains(keyword));
  }

  // ORDER BY 정렬기준 방향, createdAt 방향 (같은 값이면 등록 시각으로 가른다)
  private OrderSpecifier<?>[] orderBy(BookSearchCondition condition) {
    // QueryDSL에는 _score가 없어서 관련도 정렬은 최신순으로 대체한다
    if (condition.sortField() == BookSortField.RELEVANCE) {
      return condition.isDescending()
          ? new OrderSpecifier<?>[] {book.createdAt.desc()}
          : new OrderSpecifier<?>[] {book.createdAt.asc()};
    }
    ComparableExpressionBase<?> sortPath =
        switch (condition.sortField()) {
          case TITLE -> book.title;
          case PUBLISHED_DATE -> book.publishedDate;
          case RATING -> book.rating;
          case REVIEW_COUNT -> book.reviewCount;
          case RELEVANCE -> throw new IllegalStateException("unreachable");
        };
    if (condition.isDescending()) {
      return new OrderSpecifier<?>[] {sortPath.desc(), book.createdAt.desc()};
    }
    return new OrderSpecifier<?>[] {sortPath.asc(), book.createdAt.asc()};
  }

  // 커서 다음 행만 고른다. DESC면 "정렬값 < cursor OR (정렬값 = cursor AND createdAt < after)"
  // ASC면 부등호가 반대. 정렬 기준마다 컬럼 타입이 달라서 네 가지를 따로 쓴다
  private BooleanExpression afterCursor(BookSearchCondition condition) {
    if (condition.isFirstPage()) {
      return null;
    }
    boolean desc = condition.isDescending();
    Instant after = condition.after();
    BooleanExpression tieBreak = desc ? book.createdAt.lt(after) : book.createdAt.gt(after);

    BookSortField field = condition.sortField();
    Object cursor = field.parseCursor(condition.cursor());
    return switch (field) {
      case TITLE -> {
        String value = (String) cursor;
        yield (desc ? book.title.lt(value) : book.title.gt(value))
            .or(book.title.eq(value).and(tieBreak));
      }
      case PUBLISHED_DATE -> {
        LocalDate value = (LocalDate) cursor;
        yield (desc ? book.publishedDate.lt(value) : book.publishedDate.gt(value))
            .or(book.publishedDate.eq(value).and(tieBreak));
      }
      case RATING -> {
        Double value = (Double) cursor;
        yield (desc ? book.rating.lt(value) : book.rating.gt(value))
            .or(book.rating.eq(value).and(tieBreak));
      }
      case REVIEW_COUNT -> {
        Integer value = (Integer) cursor;
        yield (desc ? book.reviewCount.lt(value) : book.reviewCount.gt(value))
            .or(book.reviewCount.eq(value).and(tieBreak));
      }
      // 점수 커서는 무시하고 createdAt만 이어 간다 (nextCursor는 "0.0")
      case RELEVANCE -> tieBreak;
    };
  }
}
