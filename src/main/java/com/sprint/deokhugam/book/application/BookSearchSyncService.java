package com.sprint.deokhugam.book.application;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.Conflicts;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch.core.UpdateByQueryResponse;
import co.elastic.clients.json.JsonData;
import com.sprint.deokhugam.book.adapter.search.BookSearchDocument;
import com.sprint.deokhugam.book.application.required.BookRepositoryPort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.book.domain.BookEvent;
import com.sprint.deokhugam.common.search.SearchIndexManager;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

// BOOK 토픽을 ES 도서 인덱스에 반영한다. 이미 삭제된 도서의 늦은 이벤트도 삭제로 수렴시킨다
@Service
@RequiredArgsConstructor
public class BookSearchSyncService {

  private final ElasticsearchClient client;
  private final SearchIndexManager indexManager;
  private final BookRepositoryPort bookRepositoryPort;

  public void sync(BookEvent event) {
    try {
      if (event.deleted()) {
        delete(event.bookId());
        return;
      }
      Optional<Book> found = bookRepositoryPort.findActiveById(event.bookId());
      if (found.isEmpty()) {
        delete(event.bookId());
        return;
      }
      Book book = found.get();
      String alias = indexManager.booksAlias();
      indexManager.ensureAliasExists(alias, true);
      BookSearchDocument document = BookSearchDocument.from(book);
      // 재색인 중이면 스테이징에 먼저 쓴다. 라이브보다 늦게 쓰면 그 사이 스왑된 경우 변경이 사라진다
      indexManager.onStaging(
          alias,
          staging ->
              client.index(
                  request ->
                      request
                          .index(staging)
                          .id(document.getId())
                          .document(document)
                          .requireAlias(true)));
      // Alias가 없을 때 같은 이름의 일반 인덱스가 자동 생성돼 Alias를 막지 않도록 requireAlias를 건다
      client.index(
          request ->
              request
                  .index(alias)
                  .id(document.getId())
                  .document(document)
                  .requireAlias(true)
                  .refresh(Refresh.WaitFor));
      if (BookEvent.UPDATED.equals(event.eventType())) {
        updateReviewDenormalizedFields(book);
      }
    } catch (IOException e) {
      throw new IllegalStateException("ES 도서 동기화 실패. bookId=" + event.bookId(), e);
    }
  }

  private void delete(UUID bookId) throws IOException {
    String alias = indexManager.booksAlias();
    // 재색인 중이면 툼스톤을 남겨 Reader가 읽은 행이 Bulk create로 되살아나지 않게 한다
    indexManager.indexDeleteTombstone(alias, bookId.toString());
    delete(alias, bookId, Refresh.WaitFor);
  }

  private void delete(String target, UUID bookId, Refresh refresh) throws IOException {
    try {
      client.delete(request -> request.index(target).id(bookId.toString()).refresh(refresh));
    } catch (ElasticsearchException e) {
      // 인덱스·Alias가 아직 없으면 삭제할 것도 없다
      if (e.status() != 404) {
        throw e;
      }
    }
  }

  // 리뷰 문서의 도서 제목·썸네일은 비정규화 값이라 도서 수정 때 함께 맞춘다
  private void updateReviewDenormalizedFields(Book book) throws IOException {
    String reviewsAlias = indexManager.reviewsAlias();
    // 스테이징 먼저. refresh가 꺼져 있어 먼저 refresh해야 방금 적재된 리뷰까지 쿼리에 잡힌다
    indexManager.onStaging(
        reviewsAlias,
        staging -> {
          indexManager.refresh(staging);
          updateReviews(staging, book, false);
        });
    if (!indexManager.indicesForAlias(reviewsAlias).isEmpty()) {
      updateReviews(reviewsAlias, book, true);
    }
  }

  private void updateReviews(String target, Book book, boolean refresh) throws IOException {
    // 썸네일이 없으면 파라미터를 빼도 Painless에서 null로 읽힌다
    Map<String, JsonData> params = new HashMap<>();
    params.put("bookTitle", JsonData.of(book.getTitle()));
    if (book.getThumbnailUrl() != null) {
      params.put("bookThumbnailUrl", JsonData.of(book.getThumbnailUrl()));
    }
    String script =
        "ctx._source.bookTitle = params.bookTitle;"
            + " ctx._source.bookThumbnailUrl = params.bookThumbnailUrl;";

    UpdateByQueryResponse response =
        client.updateByQuery(
            request ->
                request
                    .index(target)
                    .query(
                        query ->
                            query.term(term -> term.field("bookId").value(book.getId().toString())))
                    .script(
                        scriptBuilder ->
                            scriptBuilder
                                .source(source -> source.scriptString(script))
                                .params(params))
                    .conflicts(Conflicts.Proceed)
                    .refresh(refresh));
    if (Boolean.TRUE.equals(response.timedOut()) || !response.failures().isEmpty()) {
      throw new IllegalStateException(
          "리뷰 비정규화 필드 갱신 실패. bookId=" + book.getId() + ", failures=" + response.failures());
    }
  }
}
