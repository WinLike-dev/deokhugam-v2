package com.sprint.deokhugam.review.adapter.batch;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.BatchMetricsJobListener;
import com.sprint.deokhugam.common.batch.BatchMetricsStepListener;
import com.sprint.deokhugam.common.batch.BatchSkipListener;
import com.sprint.deokhugam.common.batch.KeysetItemReader;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.search.SearchIndexManager;
import com.sprint.deokhugam.common.search.SearchReindexBatchRunner;
import com.sprint.deokhugam.review.adapter.search.ReviewSearchDocument;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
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

// 리뷰 재색인: 도서·작성자를 join해 스테이징 인덱스에 Bulk 적재한 뒤 Alias를 원자적으로 교체한다
@Slf4j
@Configuration(proxyBeanMethods = false)
public class ReviewSearchReindexBatchConfig {

  private static final String TARGET_INDEX = "targetIndex";

  @Bean
  public Job reviewReindexJob(
      JobRepository repository,
      Step reviewReindexPrepareStep,
      Step reviewReindexStep,
      Step reviewReindexSwapAliasStep,
      BatchMetricsJobListener metrics,
      JobExecutionListener reviewReindexCleanupListener) {
    return new JobBuilder(SearchReindexBatchRunner.REVIEW_REINDEX_JOB, repository)
        .validator(new DefaultJobParametersValidator(new String[] {}, new String[] {"runId"}))
        // 재시작하면 정리된 스테이징 인덱스 없이 이어 쓰게 되므로 실패 시 새 runId로 처음부터 돌린다
        .preventRestart()
        .listener(metrics)
        .listener(reviewReindexCleanupListener)
        .start(reviewReindexPrepareStep)
        .next(reviewReindexStep)
        .next(reviewReindexSwapAliasStep)
        .build();
  }

  @Bean
  public Step reviewReindexPrepareStep(
      JobRepository repository,
      PlatformTransactionManager transactionManager,
      SearchIndexManager indexManager) {
    return new StepBuilder("reviewReindexPrepareStep", repository)
        .tasklet(
            (contribution, chunkContext) -> {
              // 이전 프로세스가 남긴 고아 스테이징 인덱스를 먼저 정리한다
              indexManager.cleanupAbandonedStaging(indexManager.reviewsAlias());
              String targetIndex = indexName(indexManager.reviewsAlias());
              indexManager.createReviewsIndexForReindex(targetIndex);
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
  public Step reviewReindexStep(
      JobRepository repository,
      PlatformTransactionManager transactionManager,
      BatchJobProperties properties,
      KeysetItemReader<ReviewSearchDocument> reviewReindexReader,
      ItemWriter<ReviewSearchDocument> reviewReindexWriter,
      BatchMetricsStepListener metrics,
      BatchSkipListener skips) {
    return new StepBuilder("reviewReindexStep", repository)
        .<ReviewSearchDocument, ReviewSearchDocument>chunk(properties.chunkSize())
        .transactionManager(transactionManager)
        .reader(reviewReindexReader)
        .writer(reviewReindexWriter)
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
  public KeysetItemReader<ReviewSearchDocument> reviewReindexReader(
      NamedParameterJdbcTemplate jdbc, BatchJobProperties properties) {
    return new KeysetItemReader<>(
        lastId ->
            jdbc.query(
                """
                select r.id, r.book_id, b.title as book_title,
                       b.thumbnail_url as book_thumbnail_url, r.user_id,
                       u.name as user_nickname, r.content, r.rating, r.like_count,
                       r.comment_count, r.created_at, r.updated_at
                from reviews r
                join books b on b.id = r.book_id
                join users u on u.id = r.user_id
                where r.deleted_at is null %s
                order by r.id
                limit :pageSize
                """
                    .formatted(lastId == null ? "" : "and r.id > :lastId"),
                new MapSqlParameterSource("lastId", lastId)
                    .addValue("pageSize", properties.chunkSize()),
                (rs, rowNum) -> reviewDocument(rs)),
        document -> UUID.fromString(document.getId()));
  }

  @Bean
  @StepScope
  public ItemWriter<ReviewSearchDocument> reviewReindexWriter(
      ElasticsearchClient client,
      @Value("#{jobExecutionContext['targetIndex']}") String targetIndex,
      @Qualifier("reviewReindexReader") KeysetItemReader<ReviewSearchDocument> reader) {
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
              "ES 리뷰 bulk 색인 실패. index=" + targetIndex + ", " + details);
        }
      }
      reader.writtenThrough(UUID.fromString(chunk.getItems().getLast().getId()));
    };
  }

  @Bean
  public Step reviewReindexSwapAliasStep(
      JobRepository repository,
      PlatformTransactionManager transactionManager,
      SearchIndexManager indexManager) {
    return new StepBuilder("reviewReindexSwapAliasStep", repository)
        .tasklet(
            (contribution, chunkContext) -> {
              ExecutionContext jobContext =
                  chunkContext
                      .getStepContext()
                      .getStepExecution()
                      .getJobExecution()
                      .getExecutionContext();
              indexManager.finalizeReindex(
                  indexManager.reviewsAlias(), jobContext.getString(TARGET_INDEX));
              return RepeatStatus.FINISHED;
            },
            transactionManager)
        .build();
  }

  @Bean
  public JobExecutionListener reviewReindexCleanupListener(SearchIndexManager indexManager) {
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
          Set<String> live = indexManager.indicesForAlias(indexManager.reviewsAlias());
          if (!live.contains(targetIndex)) {
            indexManager.deleteIndex(targetIndex);
            log.info("실패한 리뷰 재색인의 스테이징 인덱스를 정리했습니다. index={}", targetIndex);
          }
        } catch (Exception e) {
          log.warn("리뷰 재색인 스테이징 인덱스 정리 실패. index={}", targetIndex, e);
        }
      }
    };
  }

  private static String indexName(String alias) {
    return alias
        + "_v"
        + DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS").format(LocalDateTime.now());
  }

  private static ReviewSearchDocument reviewDocument(ResultSet rs) throws SQLException {
    ReviewSearchDocument document = new ReviewSearchDocument();
    document.setId(rs.getObject("id", UUID.class).toString());
    document.setBookId(rs.getObject("book_id", UUID.class).toString());
    document.setBookTitle(rs.getString("book_title"));
    document.setBookThumbnailUrl(rs.getString("book_thumbnail_url"));
    document.setUserId(rs.getObject("user_id", UUID.class).toString());
    document.setUserNickname(rs.getString("user_nickname"));
    document.setContent(rs.getString("content"));
    document.setRating(rs.getInt("rating"));
    document.setLikeCount(rs.getInt("like_count"));
    document.setCommentCount(rs.getInt("comment_count"));
    document.setCreatedAt(instant(rs, "created_at"));
    document.setUpdatedAt(instant(rs, "updated_at"));
    return document;
  }

  private static String instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant().toString();
  }
}
