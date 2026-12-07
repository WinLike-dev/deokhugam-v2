package com.sprint.deokhugam.book.adapter.search;

import com.sprint.deokhugam.book.adapter.persistence.BookSearchAdapter;
import com.sprint.deokhugam.book.application.dto.BookDto;
import com.sprint.deokhugam.book.application.dto.BookSearchCondition;
import com.sprint.deokhugam.book.application.required.BookSearchPort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.common.search.SearchExecutor;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

// 설정된 엔진으로 보내고 ES 장애 시 QueryDSL로 자동 대체한다
@Primary
@Component
@RequiredArgsConstructor
public class RoutingBookSearchAdapter implements BookSearchPort {

  private static final String TARGET = "books";

  private final ElasticsearchBookSearchAdapter elasticsearchAdapter;
  private final BookSearchAdapter querydslAdapter;
  private final SearchExecutor searchExecutor;

  @Override
  public List<Book> search(BookSearchCondition condition, int size) {
    return querydslAdapter.search(condition, size);
  }

  @Override
  public long countByKeyword(String keyword) {
    return querydslAdapter.countByKeyword(keyword);
  }

  @Override
  public CursorPageResponse<BookDto> searchPage(BookSearchCondition condition, int limit) {
    return searchExecutor.execute(
        TARGET,
        () -> elasticsearchAdapter.search(condition, limit),
        () -> querydslAdapter.searchPage(condition, limit));
  }
}
