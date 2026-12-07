package com.sprint.deokhugam.common.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.indices.CreateIndexRequest;
import co.elastic.clients.elasticsearch.indices.DeleteIndexRequest;
import co.elastic.clients.elasticsearch.indices.update_aliases.Action;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 인덱스 생성과 Alias 연결. PR #13의 무중단 Alias Swap 재색인도 이 유틸을 쓴다
@Component
@RequiredArgsConstructor
public class SearchIndexManager {

  private final ElasticsearchClient client;
  private final SearchProperties properties;

  public String booksAlias() {
    return properties.getBooksAlias();
  }

  public String reviewsAlias() {
    return properties.getReviewsAlias();
  }

  public void createBooksIndex(String indexName) throws IOException {
    createIndex(indexName, SearchIndexDefinitions.bookIndexBody(booksAlias()));
  }

  public void createReviewsIndex(String indexName) throws IOException {
    createIndex(indexName, SearchIndexDefinitions.reviewIndexBody(reviewsAlias()));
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
}
