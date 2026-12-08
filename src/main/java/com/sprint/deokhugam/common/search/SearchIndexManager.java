package com.sprint.deokhugam.common.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.Conflicts;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.DeleteByQueryResponse;
import co.elastic.clients.elasticsearch.indices.CreateIndexRequest;
import co.elastic.clients.elasticsearch.indices.DeleteIndexRequest;
import co.elastic.clients.elasticsearch.indices.GetAliasResponse;
import co.elastic.clients.elasticsearch.indices.update_aliases.Action;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

// 인덱스 생성과 Alias 연결, 무중단 재색인의 스테이징 인덱스 관리
@Slf4j
@Component
@RequiredArgsConstructor
public class SearchIndexManager {

  private static final Query TOMBSTONE =
      Query.of(query -> query.term(term -> term.field("deleted").value(true)));

  private final ElasticsearchClient client;
  private final SearchProperties properties;

  public String booksAlias() {
    return properties.getBooksAlias();
  }

  public String reviewsAlias() {
    return properties.getReviewsAlias();
  }

  // 재색인 중인 스테이징 인덱스를 가리킨다. 실시간 동기화가 여기에도 써서 스왑 때 변경이 사라지지 않는다
  public String stagingAlias(String alias) {
    return alias + "_reindexing";
  }

  public void createBooksIndex(String indexName) throws IOException {
    createIndex(indexName, SearchIndexDefinitions.bookIndexBody(booksAlias()));
  }

  public void createReviewsIndex(String indexName) throws IOException {
    createIndex(indexName, SearchIndexDefinitions.reviewIndexBody(reviewsAlias()));
  }

  public void createBooksIndexForReindex(String indexName) throws IOException {
    createIndex(indexName, SearchIndexDefinitions.bookReindexIndexBody(stagingAlias(booksAlias())));
  }

  public void createReviewsIndexForReindex(String indexName) throws IOException {
    createIndex(
        indexName, SearchIndexDefinitions.reviewReindexIndexBody(stagingAlias(reviewsAlias())));
  }

  public void createIndex(String indexName, String body) throws IOException {
    CreateIndexRequest request =
        CreateIndexRequest.of(builder -> builder.index(indexName).withJson(new StringReader(body)));
    client.indices().create(request);
  }

  public boolean exists(String indexName) throws IOException {
    return client.indices().exists(builder -> builder.index(indexName)).value();
  }

  public void deleteIndex(String indexName) throws IOException {
    if (exists(indexName)) {
      client.indices().delete(DeleteIndexRequest.of(builder -> builder.index(indexName)));
    }
  }

  // 새 인덱스에 Alias를 옮긴다. oldIndex가 없으면 추가만 한다
  public void swapAlias(String alias, String newIndex, String oldIndex) throws IOException {
    List<Action> actions = new ArrayList<>();
    if (oldIndex != null) {
      actions.add(
          Action.of(
              action ->
                  action.remove(remove -> remove.index(oldIndex).alias(alias).mustExist(false))));
    }
    actions.add(
        Action.of(
            action -> action.add(add -> add.index(newIndex).alias(alias).isWriteIndex(true))));
    client.indices().updateAliases(builder -> builder.actions(actions));
  }

  // 이전 프로세스가 남긴 고아 스테이징 인덱스를 지운다. 라이브 Alias가 가리키는 인덱스는 건드리지 않는다
  public void cleanupAbandonedStaging(String alias) throws IOException {
    Set<String> live = indicesForAlias(alias);
    for (String stagingIndex : indicesForAlias(stagingAlias(alias))) {
      if (live.contains(stagingIndex)) {
        client
            .indices()
            .updateAliases(
                request ->
                    request.actions(
                        action ->
                            action.remove(
                                remove -> remove.index(stagingIndex).alias(stagingAlias(alias)))));
      } else {
        deleteIndex(stagingIndex);
        log.info("고아 스테이징 인덱스를 정리했습니다. alias={}, index={}", alias, stagingIndex);
      }
    }
  }

  // 툼스톤은 재색인 Bulk create가 삭제된 문서를 되살리지 못하게 한다
  public void indexDeleteTombstone(String alias, String id) throws IOException {
    onStaging(
        alias,
        staging ->
            client.index(
                request ->
                    request
                        .index(staging)
                        .id(id)
                        .document(Map.of("id", id, "deleted", true))
                        .requireAlias(true)
                        .refresh(Refresh.False)));
  }

  public void finalizeReindex(String alias, String newIndex) throws IOException {
    client
        .indices()
        .putSettings(
            request ->
                request
                    .index(newIndex)
                    .settings(settings -> settings.refreshInterval(time -> time.time("1s"))));
    removeTombstones(newIndex);

    Set<String> oldIndices = indicesForAlias(alias);
    List<Action> actions = new ArrayList<>();
    for (String oldIndex : oldIndices) {
      if (!oldIndex.equals(newIndex)) {
        actions.add(
            Action.of(
                action ->
                    action.remove(remove -> remove.index(oldIndex).alias(alias).mustExist(false))));
      }
    }
    String stagingAlias = stagingAlias(alias);
    actions.add(
        Action.of(
            action ->
                action.remove(
                    remove -> remove.index(newIndex).alias(stagingAlias).mustExist(false))));
    // 정리와 스왑 사이에 들어온 툼스톤도 검색에서 제외한다
    actions.add(
        Action.of(
            action ->
                action.add(
                    add ->
                        add.index(newIndex)
                            .alias(alias)
                            .isWriteIndex(true)
                            .filter(query -> query.bool(bool -> bool.mustNot(TOMBSTONE))))));
    client.indices().updateAliases(request -> request.actions(actions));

    for (String oldIndex : oldIndices) {
      if (oldIndex.equals(newIndex)) {
        continue;
      }
      try {
        deleteIndex(oldIndex);
      } catch (IOException | RuntimeException e) {
        // 스왑은 이미 끝났다. 구 인덱스 정리 실패로 재색인 성공을 깨뜨리지 않는다
        log.warn("구 인덱스 삭제 실패. index={}, cause={}", oldIndex, e.toString());
      }
    }
    try {
      removeTombstones(newIndex);
    } catch (IOException | RuntimeException e) {
      log.warn("스왑 뒤 툼스톤 정리 실패. index={}, cause={}", newIndex, e.toString());
    }
  }

  private void removeTombstones(String index) throws IOException {
    refresh(index);
    DeleteByQueryResponse response =
        client.deleteByQuery(
            request ->
                request.index(index).query(TOMBSTONE).conflicts(Conflicts.Proceed).refresh(true));
    if (Boolean.TRUE.equals(response.timedOut()) || !response.failures().isEmpty()) {
      throw new IOException("ES 툼스톤 정리 실패. index=" + index + ", failures=" + response.failures());
    }
  }

  public Set<String> indicesForAlias(String alias) throws IOException {
    try {
      GetAliasResponse response = client.indices().getAlias(request -> request.name(alias));
      return new HashSet<>(response.aliases().keySet());
    } catch (ElasticsearchException e) {
      if (e.status() == 404) {
        return Set.of();
      }
      throw e;
    }
  }

  // Alias가 없을 때 초기 인덱스를 만든다. 이름을 고정해 동시 생성 충돌을 resource_already_exists_exception으로 모은다
  public void ensureAliasExists(String alias, boolean books) throws IOException {
    if (!indicesForAlias(alias).isEmpty()) {
      return;
    }
    String indexName = alias + "_initial";
    try {
      if (books) {
        createBooksIndex(indexName);
      } else {
        createReviewsIndex(indexName);
      }
    } catch (ElasticsearchException e) {
      if (!resourceAlreadyExists(e)) {
        throw e;
      }
      // 다른 인스턴스가 먼저 만들었다. Alias 연결만 남아 있으면 그대로 쓴다
      if (indicesForAlias(alias).isEmpty()) {
        swapAlias(alias, indexName, null);
      }
    }
  }

  public void refresh(String aliasOrIndex) throws IOException {
    client.indices().refresh(request -> request.index(aliasOrIndex));
  }

  // 재색인 중이 아니면 스테이징 Alias가 없어 404가 난다. 이때는 할 일이 없으니 건너뛴다
  public void onStaging(String alias, StagingWrite write) throws IOException {
    try {
      write.run(stagingAlias(alias));
    } catch (ElasticsearchException e) {
      if (e.status() != 404) {
        throw e;
      }
    }
  }

  @FunctionalInterface
  public interface StagingWrite {
    void run(String stagingAlias) throws IOException;
  }

  private boolean resourceAlreadyExists(ElasticsearchException e) {
    return e.error() != null && "resource_already_exists_exception".equals(e.error().type());
  }
}
