package com.sprint.deokhugam.book.adapter.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOptions;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.TextQueryType;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.sprint.deokhugam.book.application.dto.BookDto;
import com.sprint.deokhugam.book.application.dto.BookSearchCondition;
import com.sprint.deokhugam.book.application.dto.BookSortField;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.common.search.SearchCursor;
import com.sprint.deokhugam.common.search.SearchEngine;
import com.sprint.deokhugam.common.search.SearchProperties;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// Nori 형태소 분석기로 도서를 검색한다. _score 정렬과 search_after 커서를 함께 쓴다
@Component
@RequiredArgsConstructor
public class ElasticsearchBookSearchAdapter {

  private static final String CREATED_AT = "createdAt";

  private final ElasticsearchClient client;
  private final SearchProperties properties;

  public CursorPageResponse<BookDto> search(BookSearchCondition condition, int limit) {
    try {
      SearchResponse<BookSearchDocument> response =
          client.search(
              request -> {
                request
                    .index(properties.getBooksAlias())
                    .query(query(condition.keyword()))
                    .size(limit + 1)
                    .trackTotalHits(track -> track.enabled(true))
                    .allowPartialSearchResults(false)
                    .sort(sorts(condition));
                List<FieldValue> searchAfter = searchAfter(condition);
                if (!searchAfter.isEmpty()) {
                  request.searchAfter(searchAfter);
                }
                return request;
              },
              BookSearchDocument.class);

      if (response.timedOut()) {
        throw new IllegalStateException("Elasticsearch 도서 검색 시간 초과");
      }
      return toPage(response, condition, limit);
    } catch (IOException e) {
      throw new IllegalStateException("Elasticsearch 도서 검색 실패", e);
    }
  }

  private Query query(String keyword) {
    if (keyword == null || keyword.isBlank()) {
      return Query.of(query -> query.matchAll(all -> all));
    }
    return Query.of(
        query ->
            query.bool(
                bool ->
                    bool.should(
                            should ->
                                should.multiMatch(
                                    match ->
                                        match
                                            .query(keyword)
                                            .type(TextQueryType.BestFields)
                                            .operator(Operator.And)
                                            .fields(
                                                "title^3",
                                                "author^2",
                                                "publisher^1.5",
                                                "description^1")))
                        .should(
                            should ->
                                should.term(term -> term.field("isbn").value(keyword).boost(4.0f)))
                        .should(
                            should ->
                                should.match(
                                    match -> match.field("isbn.ngram").query(keyword).boost(2.0f)))
                        .should(
                            should ->
                                should.multiMatch(
                                    match ->
                                        match
                                            .query(keyword)
                                            .type(TextQueryType.BestFields)
                                            .operator(Operator.And)
                                            .fields("title.ngram^0.5", "author.ngram^0.5")))
                        .minimumShouldMatch("1")));
  }

  private List<SortOptions> sorts(BookSearchCondition condition) {
    SortOrder order = condition.isDescending() ? SortOrder.Desc : SortOrder.Asc;
    List<SortOptions> sorts = new ArrayList<>();
    switch (condition.sortField()) {
      case TITLE -> sorts.add(fieldSort("title.keyword", order));
      case PUBLISHED_DATE -> sorts.add(fieldSort("publishedDate", order));
      case RATING -> sorts.add(fieldSort("rating", order));
      case REVIEW_COUNT -> sorts.add(fieldSort("reviewCount", order));
      case RELEVANCE -> sorts.add(SortOptions.of(sort -> sort.score(score -> score.order(order))));
    }
    sorts.add(fieldSort(CREATED_AT, order));
    sorts.add(fieldSort("id", order));
    return sorts;
  }

  private SortOptions fieldSort(String field, SortOrder order) {
    return SortOptions.of(sort -> sort.field(fieldSort -> fieldSort.field(field).order(order)));
  }

  private List<FieldValue> searchAfter(BookSearchCondition condition) {
    if (condition.isFirstPage()) {
      return List.of();
    }
    SearchCursor cursor = SearchCursor.decode(condition.cursor());
    Object sortValue = condition.sortField().parseCursor(condition.cursor());
    boolean ascending = !condition.isDescending();
    FieldValue primary =
        switch (condition.sortField()) {
          case TITLE -> FieldValue.of((String) sortValue);
          case PUBLISHED_DATE -> FieldValue.of(SearchCursor.epochMillis((LocalDate) sortValue));
          case RATING, RELEVANCE -> FieldValue.of((Double) sortValue);
          case REVIEW_COUNT -> FieldValue.of(((Integer) sortValue).longValue());
        };
    return List.of(
        primary,
        FieldValue.of(SearchCursor.epochNanos(condition.after())),
        FieldValue.of(cursor.elasticsearchId(ascending)));
  }

  private CursorPageResponse<BookDto> toPage(
      SearchResponse<BookSearchDocument> response, BookSearchCondition condition, int limit) {
    List<Hit<BookSearchDocument>> hits = response.hits().hits();
    boolean hasNext = hits.size() > limit;
    List<Hit<BookSearchDocument>> page = hasNext ? hits.subList(0, limit) : hits;
    List<BookDto> content = page.stream().map(hit -> hit.source().toDto()).toList();

    long totalElements =
        response.hits().total() == null ? content.size() : response.hits().total().value();

    if (!hasNext) {
      return new CursorPageResponse<>(content, null, null, content.size(), totalElements, false);
    }

    BookDto last = content.getLast();
    Object sortValue =
        condition.sortField() == BookSortField.RELEVANCE
            ? page.getLast().sort().getFirst()._toJsonString()
            : condition.sortField().cursorOf(last);
    String nextCursor = SearchCursor.encode(SearchEngine.ELASTICSEARCH, last.id(), sortValue);
    return new CursorPageResponse<>(
        content, nextCursor, last.createdAt(), content.size(), totalElements, true);
  }
}
