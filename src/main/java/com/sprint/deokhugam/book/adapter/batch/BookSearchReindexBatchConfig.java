package com.sprint.deokhugam.book.adapter.batch;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import com.sprint.deokhugam.book.adapter.search.BookSearchDocument;
import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.BatchMetricsJobListener;
import com.sprint.deokhugam.common.batch.BatchMetricsStepListener;
import com.sprint.deokhugam.common.batch.BatchSkipListener;
import com.sprint.deokhugam.common.batch.KeysetItemReader;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.search.SearchIndexManager;
import com.sprint.deokhugam.common.search.SearchReindexBatchRunner;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.DefaultJobParametersValidator;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

// 도서 재색인: 스테이징 인덱스 Bulk 적재 → 검색 Alias를 원자적으로 교체. 실패하면 기존 라이브 인덱스는 그대로 둔다
@Slf4j
@Configuration(proxyBeanMethods = false)
public class BookSearchReindexBatchConfig {

  private static final String TARGET_INDEX = "targetIndex";

  @Bean
  public Job bookReindexJob(
      JobRepository repository,
      Step bookReindexPrepareStep,
      Step bookReindexStep,
      Step bookReindexSwapAliasStep,
      BatchMetricsJobListener metrics,
      JobExecutionListener bookReindexCleanupListener) {
    return new JobBuilder(SearchReindexBatchRunner.BOOK_REINDEX_JOB, repository)
        .validator(new DefaultJobParametersValidator(new String[] {}, new String[] {"runId"}))
        // 재시작하면 정리된 스테이징 인덱스 없이 이어 쓰게 되므로 실패 시 새 runId로 처음부터 돌린다
        .preventRestart()
        .listener(metrics)
        .listener(bookReindexCleanupListener)
        .start(bookReindexPrepareStep)
        .next(bookReindexStep)
        .next(bookReindexSwapAliasStep)
        .build();
  }

  @Bean
  public Step bookReindexPrepareStep(
      JobRepository repository,
      PlatformTransactionManager transactionManager,
      SearchIndexManager indexManager) {
    return new StepBuilder("bookReindexPrepareStep", repository)
        .tasklet(
            (contribution, chunkContext) -> {
              // 이전 프로세스가 남긴 고아 스테이징 인덱스를 먼저 정리한다
              indexManager.cleanupAbandonedStaging(indexManager.booksAlias());
              String targetIndex = indexName(indexManager.booksAlias());
              indexManager.createBooksIndexForReindex(targetIndex);
              ExecutionContext jobContext =
                  chunkContext
                      .getStepContext()
                      .getStepExecution()
                      .getJobExecution()
                      .getExecutionContext();
              jobContext.putString(TARGET_INDEX, targetIndex);
              return RepeatStatus.FINISHED;
            },
            transactionManager)
        .build();
  }

  @Bean
  public Step bookReindexStep(
      JobRepository repository,
      PlatformTransactionManager transactionManager,
      BatchJobProperties properties,
      KeysetItemReader<BookSearchDocument> bookReindexReader,
      ItemWriter<BookSearchDocument> bookReindexWriter,
      BatchMetricsStepListener metrics,
      BatchSkipListener skips) {
    return new StepBuilder("bookReindexStep", repository)
        .<BookSearchDocument, BookSearchDocument>chunk(properties.chunkSize())
        .transactionManager(transactionManager)
        .reader(bookReindexReader)
        .writer(bookReindexWriter)
        .faultTolerant()
        .retry(IOException.class)
        .retryLimit(properties.retryLimit())
        .skip(BusinessException.class)
        .skipLimit(properties.skipLimit())
        .skipListener(skips)
        .listener(metrics)
        .build();
  }

  @Bean
  @StepScope
  public KeysetItemReader<BookSearchDocument> bookReindexReader(
      NamedParameterJdbcTemplate jdbc, BatchJobProperties properties) {
    return new KeysetItemReader<>(
        lastId ->
            jdbc.query(
                """
                select id, title, author, description, publisher, isbn, published_date,
                       thumbnail_url, review_count, rating, created_at, updated_at
                from books
                where deleted_at is null %s
                order by id
                limit :pageSize
                """
                    .formatted(lastId == null ? "" : "and id > :lastId"),
                new MapSqlParameterSource("lastId", lastId)
                    .addValue("pageSize", properties.chunkSize()),
                (rs, rowNum) -> bookDocument(rs)),
        document -> UUID.fromString(document.getId()));
  }

  @Bean
  @StepScope
  public ItemWriter<BookSearchDocument> bookReindexWriter(
      ElasticsearchClient client,
      @Value("#{jobExecutionContext['targetIndex']}") String targetIndex,
      @Qualifier("bookReindexReader") KeysetItemReader<BookSearchDocument> reader) {
    return chunk -> {
      if (chunk.isEmpty()) {
        return;
      }
      List<BulkOperation> operations =
          chunk.getItems().stream()
              .map(
                  document ->
                      BulkOperation.of(
                          operation ->
                              operation.create(
                                  create ->
                                      create
                                          .index(targetIndex)
                                          .id(document.getId())
                                          .document(document))))
              .toList();
      BulkResponse response = client.bulk(request -> request.operations(operations));
      if (response.errors()) {
        // 409는 실시간 동기화가 먼저 쓴 최신 문서라 덮어쓰지 않고 넘긴다
        String details =
            response.items().stream()
                .filter(item -> item.error() != null && item.status() != 409)
                .map(item -> item.id() + ": " + item.error().reason())
                .collect(Collectors.joining(", "));
        if (!details.isEmpty()) {
          throw new IllegalStateException(
              "ES 도서 bulk 색인 실패. index=" + targetIndex + ", " + details);
        }
      }
      reader.writtenThrough(UUID.fromString(chunk.getItems().getLast().getId()));
    };
  }

  @Bean
  public Step bookReindexSwapAliasStep(
      JobRepository repository,
      PlatformTransactionManager transactionManager,
      SearchIndexManager indexManager) {
    return new StepBuilder("bookReindexSwapAliasStep", repository)
        .tasklet(
            (contribution, chunkContext) -> {
              ExecutionContext jobContext =
                  chunkContext
                      .getStepContext()
                      .getStepExecution()
                      .getJobExecution()
                      .getExecutionContext();
              indexManager.finalizeReindex(
                  indexManager.booksAlias(), jobContext.getString(TARGET_INDEX));
              return RepeatStatus.FINISHED;
            },
            transactionManager)
        .build();
  }

  @Bean
  public JobExecutionListener bookReindexCleanupListener(SearchIndexManager indexManager) {
    return new JobExecutionListener() {
      @Override
      public void afterJob(JobExecution execution) {
        if (execution.getStatus() == BatchStatus.COMPLETED) {
          return;
        }
        String targetIndex = execution.getExecutionContext().getString(TARGET_INDEX);
        if (targetIndex == null) {
          return;
        }
        try {
          Set<String> live = indexManager.indicesForAlias(indexManager.booksAlias());
          if (!live.contains(targetIndex)) {
            indexManager.deleteIndex(targetIndex);
            log.info("실패한 도서 재색인의 스테이징 인덱스를 정리했습니다. index={}", targetIndex);
          }
        } catch (Exception e) {
          log.warn("도서 재색인 스테이징 인덱스 정리 실패. index={}", targetIndex, e);
        }
      }
    };
  }

  private static String indexName(String alias) {
    return alias
        + "_v"
        + DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS").format(LocalDateTime.now());
  }

  private static BookSearchDocument bookDocument(ResultSet rs) throws SQLException {
    BookSearchDocument document = new BookSearchDocument();
    document.setId(rs.getObject("id", UUID.class).toString());
    document.setTitle(rs.getString("title"));
    document.setAuthor(rs.getString("author"));
    document.setDescription(rs.getString("description"));
    document.setPublisher(rs.getString("publisher"));
    document.setIsbn(rs.getString("isbn"));
    document.setPublishedDate(rs.getObject("published_date", LocalDate.class).toString());
    document.setThumbnailUrl(rs.getString("thumbnail_url"));
    document.setReviewCount(rs.getInt("review_count"));
    document.setRating(rs.getDouble("rating"));
    document.setCreatedAt(instant(rs, "created_at"));
    document.setUpdatedAt(instant(rs, "updated_at"));
    return document;
  }

  private static String instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant().toString();
  }
}
