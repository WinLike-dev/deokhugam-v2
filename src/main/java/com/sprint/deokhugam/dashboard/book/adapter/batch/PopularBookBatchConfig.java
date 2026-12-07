package com.sprint.deokhugam.dashboard.book.adapter.batch;

import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.BatchMetricsJobListener;
import com.sprint.deokhugam.common.batch.BatchMetricsStepListener;
import com.sprint.deokhugam.common.batch.BatchSkipListener;
import com.sprint.deokhugam.common.batch.RankingBatchRunner;
import com.sprint.deokhugam.common.batch.SnapshotIds;
import com.sprint.deokhugam.common.cache.CacheInvalidation;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.common.ranking.RankingRange;
import com.sprint.deokhugam.dashboard.book.application.provided.query.PopularBookQuery;
import com.sprint.deokhugam.dashboard.book.application.provided.query.PopularBookSearchCondition;
import com.sprint.deokhugam.dashboard.book.domain.PopularBook;
import java.time.LocalDate;
import java.util.UUID;
import javax.sql.DataSource;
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
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;
import org.springframework.batch.infrastructure.item.database.builder.JdbcCursorItemReaderBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/*
 v1.0은 기간 안 리뷰가 있는 도서 전체(ALL_TIME 5만 건)를 Book 엔티티로 올려 메모리에서 정렬했다.
 집계·정렬·순위는 DB가 하고, 배치는 상위 20위만 청크로 읽어 (period, base_date, book_id) 기준으로 upsert 한다.
 정리 Step은 이번 실행이 쓰지 않은 같은 기준일 행을 지워 재실행해도 결과가 같다.

 Reader 선택 (docs/performance/04-spring-batch-chunk-and-restart.md)
 - 결과가 최대 20행이라 페이지를 나눌 이유가 없다. 작성한 SQL을 그대로 한 번 실행하는 커서 Reader를 쓴다.
 - 기간 경계는 서버가 계산한 값이라 리터럴로 넣는다. 바인드하면 반복 실행 뒤 generic plan이 쓰일 수 있고, MONTHLY에서 두 배 가까이 느렸다.
*/
@Slf4j
@Configuration
public class PopularBookBatchConfig {

  static final int MAX_RANK = 20;

  @Bean
  public Job popularBookRankingJob(
      JobRepository jobRepository,
      Step popularBookRankingStep,
      Step popularBookCleanupStep,
      BatchMetricsJobListener metricsListener,
      JobExecutionListener popularBookCacheRefreshListener) {
    return new JobBuilder(RankingBatchRunner.POPULAR_BOOK_JOB, jobRepository)
        .validator(
            new DefaultJobParametersValidator(
                new String[] {"period", "baseDate"}, new String[] {"runId"}))
        .listener(metricsListener)
        .listener(popularBookCacheRefreshListener)
        .start(popularBookRankingStep)
        .next(popularBookCleanupStep)
        .build();
  }

  @Bean
  public Step popularBookRankingStep(
      JobRepository jobRepository,
      PlatformTransactionManager transactionManager,
      BatchJobProperties properties,
      JdbcCursorItemReader<RankedBook> popularBookReader,
      PopularBookUpsertWriter popularBookWriter,
      BatchMetricsStepListener metricsListener,
      BatchSkipListener skipListener) {
    return new StepBuilder("popularBookRankingStep", jobRepository)
        .<RankedBook, PopularBookRow>chunk(properties.chunkSize())
        .transactionManager(transactionManager)
        .reader(popularBookReader)
        .processor(popularBookProcessor())
        .writer(popularBookWriter)
        .faultTolerant()
        .retry(TransientDataAccessException.class)
        .retryLimit(properties.retryLimit())
        .skip(BusinessException.class)
        .skipLimit(properties.skipLimit())
        .skipListener(skipListener)
        .listener(popularBookWriter)
        .listener(SnapshotIds.promotion(PopularBookUpsertWriter.WRITTEN_IDS))
        .listener(metricsListener)
        .build();
  }

  @Bean
  @StepScope
  public JdbcCursorItemReader<RankedBook> popularBookReader(
      DataSource dataSource,
      @Value("#{jobParameters['period']}") String period,
      @Value("#{jobParameters['baseDate']}") LocalDate baseDate) {
    String inRange = "";
    if (RankingPeriod.valueOf(period).rangeOf(baseDate) instanceof RankingRange.Between range) {
      inRange =
          "and r.created_at >= '%s'::timestamptz and r.created_at < '%s'::timestamptz"
              .formatted(range.startAt(), range.endAt());
    }

    // 점수식과 동점 처리(리뷰 수 → 도서 등록일 → id)는 PopularBook.calculateScore, PopularBookRanker와 같다
    // 전체를 window로 정렬하지 않고 ORDER BY ... LIMIT로 상위만 고른 뒤(top-N heapsort) 순위를 붙인다
    String sql =
        """
        select t.book_id, t.review_count, t.average_rating,
               row_number() over (
                   order by t.score desc, t.review_count desc, t.book_created_at, t.book_id) as rank_no
        from (select b.id as book_id,
                     b.created_at as book_created_at,
                     count(*) as review_count,
                     avg(r.rating::float8) as average_rating,
                     count(*)::float8 * 0.4::float8 + avg(r.rating::float8) * 0.6::float8 as score
              from reviews r
              join books b on b.id = r.book_id
              where r.deleted_at is null and b.deleted_at is null %s
              group by b.id, b.created_at
              order by score desc, review_count desc, book_created_at, book_id
              limit %d) t
        order by rank_no
        """
            .formatted(inRange, MAX_RANK);

    return new JdbcCursorItemReaderBuilder<RankedBook>()
        .name("popularBookReader")
        .dataSource(dataSource)
        .sql(sql)
        .rowMapper(
            (rs, rowNum) ->
                new RankedBook(
                    rs.getObject("book_id", UUID.class),
                    rs.getLong("review_count"),
                    rs.getDouble("average_rating"),
                    rs.getLong("rank_no")))
        .build();
  }

  // 평점 범위를 벗어난 데이터는 BusinessException으로 건너뛴다
  private ItemProcessor<RankedBook, PopularBookRow> popularBookProcessor() {
    return item ->
        new PopularBookRow(
            item.bookId(),
            item.reviewCount(),
            item.averageRating(),
            PopularBook.calculateScore(item.reviewCount(), item.averageRating()),
            item.rank());
  }

  @Bean
  @StepScope
  public PopularBookUpsertWriter popularBookWriter(
      JdbcTemplate jdbcTemplate,
      @Value("#{jobParameters['period']}") String period,
      @Value("#{jobParameters['baseDate']}") LocalDate baseDate) {
    return new PopularBookUpsertWriter(jdbcTemplate, RankingPeriod.valueOf(period), baseDate);
  }

  @Bean
  public Step popularBookCleanupStep(
      JobRepository jobRepository,
      PlatformTransactionManager transactionManager,
      JdbcTemplate jdbcTemplate) {
    return new StepBuilder("popularBookCleanupStep", jobRepository)
        .tasklet(
            (contribution, chunkContext) -> {
              JobExecution job = chunkContext.getStepContext().getStepExecution().getJobExecution();
              ExecutionContext context = job.getExecutionContext();
              UUID[] written = SnapshotIds.read(context, PopularBookUpsertWriter.WRITTEN_IDS);
              String period = job.getJobParameters().getString("period");
              LocalDate baseDate = job.getJobParameters().getLocalDate("baseDate");
              int deleted =
                  jdbcTemplate.update(
                      "delete from popular_books"
                          + " where period = ? and base_date = ? and book_id <> all(?)",
                      ps -> {
                        ps.setString(1, period);
                        ps.setObject(2, baseDate);
                        ps.setArray(3, ps.getConnection().createArrayOf("uuid", written));
                      });
              log.info(
                  "인기 도서 순위 밖 행 정리. period={}, baseDate={}, deleted={}", period, baseDate, deleted);
              return RepeatStatus.FINISHED;
            },
            transactionManager)
        .build();
  }

  @Bean
  public JobExecutionListener popularBookCacheRefreshListener(
      CacheInvalidation cacheInvalidation, PopularBookQuery popularBookQuery) {
    return new JobExecutionListener() {
      @Override
      public void afterJob(JobExecution execution) {
        if (execution.getStatus() != BatchStatus.COMPLETED) {
          return;
        }
        RankingPeriod period =
            RankingPeriod.valueOf(execution.getJobParameters().getString("period"));
        cacheInvalidation.refresh(
            CacheRegion.POPULAR_BOOKS,
            period + ":",
            () ->
                popularBookQuery.searchPopularBooksByPagination(
                    new PopularBookSearchCondition(period, Direction.ASC, null, null, MAX_RANK)));
      }
    };
  }
}
