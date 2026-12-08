package com.sprint.deokhugam.review.application;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.Refresh;
import com.sprint.deokhugam.common.search.SearchIndexManager;
import com.sprint.deokhugam.review.adapter.search.ReviewSearchDocument;
import com.sprint.deokhugam.review.application.required.ReviewRepositoryPort;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.ReviewEvent;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

// REVIEW 토픽을 ES 리뷰 인덱스에 반영한다. 이미 삭제된 리뷰의 늦은 이벤트도 삭제로 수렴시킨다
@Service
@RequiredArgsConstructor
public class ReviewSearchSyncService {

  private final ElasticsearchClient client;
  private final SearchIndexManager indexManager;
  private final ReviewRepositoryPort reviewRepositoryPort;

  public void sync(ReviewEvent event) {
    try {
      if (event.deleted()) {
        delete(event.reviewId());
        return;
      }
      Optional<Review> found = reviewRepositoryPort.findActiveWithBookAndUserById(event.reviewId());
      if (found.isEmpty()) {
        delete(event.reviewId());
        return;
      }
      String alias = indexManager.reviewsAlias();
      indexManager.ensureAliasExists(alias, false);
      ReviewSearchDocument document = ReviewSearchDocument.from(found.get());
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
      client.index(
          request ->
              request
                  .index(alias)
                  .id(document.getId())
                  .document(document)
                  .requireAlias(true)
                  .refresh(Refresh.WaitFor));
    } catch (IOException e) {
      throw new IllegalStateException("ES 리뷰 동기화 실패. reviewId=" + event.reviewId(), e);
    }
  }

  private void delete(UUID reviewId) throws IOException {
    String alias = indexManager.reviewsAlias();
    // 재색인 중이면 툼스톤을 남겨 Reader가 읽은 행이 Bulk create로 되살아나지 않게 한다
    indexManager.indexDeleteTombstone(alias, reviewId.toString());
    delete(alias, reviewId, Refresh.WaitFor);
  }

  private void delete(String target, UUID reviewId, Refresh refresh) throws IOException {
    try {
      client.delete(request -> request.index(target).id(reviewId.toString()).refresh(refresh));
    } catch (ElasticsearchException e) {
      // 인덱스·Alias가 아직 없으면 삭제할 것도 없다
      if (e.status() != 404) {
        throw e;
      }
    }
  }
}
