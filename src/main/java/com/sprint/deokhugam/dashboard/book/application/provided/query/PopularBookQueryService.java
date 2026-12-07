package com.sprint.deokhugam.dashboard.book.application.provided.query;

import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.cache.CacheTransactions;
import com.sprint.deokhugam.common.cache.RedisLookAsideCache;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.dashboard.book.application.required.PopularBookQueryPort;
import com.sprint.deokhugam.dashboard.book.application.res.PopularBookResponse;
import com.sprint.deokhugam.dashboard.book.domain.PopularBook;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

@RequiredArgsConstructor
@Service
public class PopularBookQueryService implements PopularBookQuery {
  private static final TypeReference<CursorPageResponse<PopularBookResponse>> PAGE =
      new TypeReference<>() {};

  private final PopularBookQueryPort popularBookQueryPort;
  private final RedisLookAsideCache cache;
  private final CacheTransactions cacheTransactions;

  @Override
  @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
  public CursorPageResponse<PopularBookResponse> searchPopularBooksByPagination(
      PopularBookSearchCondition condition) {
    return cache.get(
        CacheRegion.POPULAR_BOOKS,
        condition.period() + ":" + condition.direction() + ":" + condition.limit(),
        condition.cursor() == null && condition.after() == null,
        PAGE,
        () -> cacheTransactions.readSnapshot(() -> loadPage(condition)));
  }

  private CursorPageResponse<PopularBookResponse> loadPage(PopularBookSearchCondition condition) {
    List<PopularBook> popularBookList = popularBookQueryPort.search(condition);
    List<PopularBookResponse> responses =
        popularBookList.stream().map(PopularBookResponse::from).toList();

    long totalElements = popularBookQueryPort.count(condition);
    return CursorPageResponse.of(
        responses,
        condition.limit(),
        PopularBookResponse::rank,
        PopularBookResponse::createdAt,
        totalElements);
  }
}
