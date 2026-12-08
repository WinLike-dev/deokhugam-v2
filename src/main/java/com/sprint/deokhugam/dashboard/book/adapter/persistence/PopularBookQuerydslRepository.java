package com.sprint.deokhugam.dashboard.book.adapter.persistence;

import static com.sprint.deokhugam.dashboard.book.domain.QPopularBook.popularBook;

import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.jpa.JPAExpressions;
import com.querydsl.jpa.impl.JPAQueryFactory;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.dashboard.book.application.provided.query.PopularBookSearchCondition;
import com.sprint.deokhugam.dashboard.book.domain.PopularBook;
import com.sprint.deokhugam.dashboard.book.domain.QPopularBook;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@RequiredArgsConstructor
@Repository
public class PopularBookQuerydslRepository {
  private final JPAQueryFactory queryFactory;

  public List<PopularBook> searchByCondition(PopularBookSearchCondition condition) {
    return queryFactory
        .selectFrom(popularBook)
        .join(popularBook.book)
        .fetchJoin()
        .where(
            latestRanking(condition.period()),
            popularBook.book.deletedAt.isNull(),
            cursorCondition(condition))
        .orderBy(condition.isDescending() ? popularBook.rank.desc() : popularBook.rank.asc())
        .limit(condition.limit() + 1L)
        .fetch();
  }

  public long countByCondition(PopularBookSearchCondition condition) {
    Long count =
        queryFactory
            .select(popularBook.count())
            .from(popularBook)
            .where(latestRanking(condition.period()), popularBook.book.deletedAt.isNull())
            .fetchOne();
    return count == null ? 0L : count;
  }

  private BooleanExpression latestRanking(RankingPeriod period) {
    QPopularBook snapshot = new QPopularBook("snapshot");
    return popularBook
        .period
        .eq(period)
        .and(
            popularBook.baseDate.eq(
                JPAExpressions.select(snapshot.baseDate.max())
                    .from(snapshot)
                    .where(snapshot.period.eq(period))));
  }

  // after 안함
  private BooleanExpression cursorCondition(PopularBookSearchCondition condition) {
    if (condition.isFirstPage()) return null;

    return condition.isDescending()
        ? popularBook.rank.lt(condition.cursor())
        : popularBook.rank.gt(condition.cursor());
  }

  public void deleteByBookId(UUID bookId) {
    queryFactory.delete(popularBook).where(popularBook.book.id.eq(bookId)).execute();
  }
}
