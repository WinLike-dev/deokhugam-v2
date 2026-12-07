package com.sprint.deokhugam.review.adapter.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOptions;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.TextQueryType;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.common.search.SearchCursor;
import com.sprint.deokhugam.common.search.SearchEngine;
import com.sprint.deokhugam.common.search.SearchProperties;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// Nori 형태소 분석기로 리뷰를 검색한다
@Component
@RequiredArgsConstructor
public class ElasticsearchReviewSearchAdapter {

  private static final String CREATED_AT = "createdAt";

  private final ElasticsearchClient client;
  private final SearchProperties properties;

  public CursorPageResponse<ReviewResponse> search(ReviewSearchCondition condition) {
    try {
      SearchResponse<ReviewSearchDocument> response =
          client.search(
              request -> {
                request
                    .index(properties.getReviewsAlias())
                    .query(query(condition))
                    .size(condition.limit() + 1)
                    .trackTotalHits(track -> track.enabled(true))
                    .allowPartialSearchResults(false)
                    .sort(sorts(condition));
                List<FieldValue> searchAfter = searchAfter(condition);
                if (!searchAfter.isEmpty()) {
                  request.searchAfter(searchAfter);
                }
                return request;
              },
              ReviewSearchDocument.class);

      if (response.timedOut()) {
        throw new IllegalStateException("Elasticsearch 리뷰 검색 시간 초과");
      }
      return toPage(response, condition);
    } catch (IOException e) {
      throw new IllegalStateException("Elasticsearch 리뷰 검색 실패", e);
    }
  }

  private Query query(ReviewSearchCondition condition) {
    String keyword =
        condition.keyword() == null || condition.keyword().isBlank()
            ? null
            : condition.keyword().trim();
    return Query.of(
        query ->
            query.bool(
                bool -> {
                  if (condition.userId() != null) {
                    bool.filter(
                        filter ->
                            filter.term(
                                term -> term.field("userId").value(condition.userId().toString())));
                  }
                  if (condition.bookId() != null) {
                    bool.filter(
                        filter ->
                            filter.term(
                                term -> term.field("bookId").value(condition.bookId().toString())));
                  }
                  if (keyword != null) {
                    bool.should(
                            should ->
                                should.multiMatch(
                                    match ->
                                        match
                                            .query(keyword)
                                            .type(TextQueryType.BestFields)
                                            .operator(Operator.And)
                                            .fields(
                                                "content^3", "bookTitle^2", "userNickname^1.5")))
                        .should(
                            should ->
                                should.multiMatch(
                                    match ->
                                        match
                                            .query(keyword)
                                            .type(TextQueryType.BestFields)
                                            .operator(Operator.And)
                                            .fields(
                                                "bookTitle.ngram^0.5", "userNickname.ngram^0.5")))
                        .minimumShouldMatch("1");
                  }
                  return bool;
                }));
  }

  private List<SortOptions> sorts(ReviewSearchCondition condition) {
    SortOrder order = isAscending(condition.direction()) ? SortOrder.Asc : SortOrder.Desc;
    List<SortOptions> sorts = new ArrayList<>();
    switch (orderBy(condition)) {
      case "rating" -> {
        sorts.add(fieldSort("rating", order));
        sorts.add(fieldSort(CREATED_AT, order));
      }
      case "relevance" -> {
        sorts.add(SortOptions.of(sort -> sort.score(score -> score.order(order))));
        sorts.add(fieldSort(CREATED_AT, order));
      }
      default -> sorts.add(fieldSort(CREATED_AT, order));
    }
    sorts.add(fieldSort("id", order));
    return sorts;
  }

  private SortOptions fieldSort(String field, SortOrder order) {
    return SortOptions.of(sort -> sort.field(fieldSort -> fieldSort.field(field).order(order)));
  }

  private List<FieldValue> searchAfter(ReviewSearchCondition condition) {
    if (condition.cursor() == null) {
      return List.of();
    }
    SearchCursor cursor = SearchCursor.decode(condition.cursor());
    List<FieldValue> values = new ArrayList<>();
    Instant createdAt = condition.after();
    switch (orderBy(condition)) {
      case "rating" -> values.add(FieldValue.of(Integer.parseInt(cursor.value())));
      case "relevance" -> values.add(FieldValue.of(SearchCursor.score(cursor.value())));
      // QueryDSL처럼 createdAt 정렬은 cursor 값을 기준으로 이어 간다
      default -> createdAt = Instant.parse(cursor.value());
    }
    values.add(FieldValue.of(SearchCursor.epochNanos(createdAt)));
    values.add(FieldValue.of(cursor.elasticsearchId(isAscending(condition.direction()))));
    return values;
  }

  private CursorPageResponse<ReviewResponse> toPage(
      SearchResponse<ReviewSearchDocument> response, ReviewSearchCondition condition) {
    List<Hit<ReviewSearchDocument>> hits = response.hits().hits();
    boolean hasNext = hits.size() > condition.limit();
    List<Hit<ReviewSearchDocument>> page = hasNext ? hits.subList(0, condition.limit()) : hits;
    List<ReviewResponse> content =
        page.stream().map(hit -> hit.source().toResponse(false)).toList();

    long totalElements =
        response.hits().total() == null ? content.size() : response.hits().total().value();

    if (!hasNext) {
      return new CursorPageResponse<>(content, null, null, content.size(), totalElements, false);
    }

    ReviewResponse last = content.getLast();
    Object sortValue =
        switch (orderBy(condition)) {
          case "rating" -> last.rating();
          case "relevance" -> page.getLast().sort().getFirst()._toJsonString();
          default -> last.createdAt();
        };
    String nextCursor = SearchCursor.encode(SearchEngine.ELASTICSEARCH, last.id(), sortValue);
    return new CursorPageResponse<>(
        content, nextCursor, last.createdAt(), content.size(), totalElements, true);
  }

  private String orderBy(ReviewSearchCondition condition) {
    return condition.orderBy() == null ? CREATED_AT : condition.orderBy();
  }

  private boolean isAscending(String direction) {
    return "ASC".equalsIgnoreCase(direction);
  }
}
