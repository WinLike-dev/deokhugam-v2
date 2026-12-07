package com.sprint.deokhugam.dashboard.review.adapter.batch;

import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.BatchMetricsJobListener;
import com.sprint.deokhugam.common.batch.BatchMetricsStepListener;
import com.sprint.deokhugam.common.batch.BatchSkipListener;
import com.sprint.deokhugam.common.batch.RankingBatchRunner;
import com.sprint.deokhugam.common.batch.SnapshotIds;
import com.sprint.deokhugam.common.cache.CacheInvalidation;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.outbox.DomainEventPublisher;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.common.ranking.RankingRange;
import com.sprint.deokhugam.dashboard.review.application.dto.PopularReviewSearchCondition;
import com.sprint.deokhugam.dashboard.review.application.provided.PopularReviewUseCase;
import com.sprint.deokhugam.dashboard.review.domain.PopularReview;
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
 v1.0은 기간 안 좋아요·댓글을 리뷰별로 센 두 Map(ALL_TIME 20만·15만 건)을 메모리에서 합쳐 정렬했다.
 합산·정렬·순위는 DB가 하고, 배치는 상위 20위만 청크로 읽어 기간 스냅샷을 교체한다.
 좋아요·댓글을 리뷰별로 따로 센 뒤 FULL JOIN 하고, ORDER BY ... LIMIT로 상위만 고른다(top-N heapsort).
 도서 배치와 같이 커서 Reader와 리터럴 기간 경계를 쓴다.
*/
@Slf4j
@Configuration
public class PopularReviewBatchConfig {

  static final int MAX_RANK = 20;

  @Bean
  public Job popularReviewRankingJob(
      JobRepository jobRepository,
      Step popularReviewRankingStep,
      Step popularReviewCleanupStep,
      BatchMetricsJobListener metricsListener,
      JobExecutionListener popularReviewCacheRefreshListener) {
    return new JobBuilder(RankingBatchRunner.POPULAR_REVIEW_JOB, jobRepository)
        .validator(
            new DefaultJobParametersValidator(
                new String[] {"period", "baseDate"}, new String[] {"runId"}))
        .listener(metricsListener)
        .listener(popularReviewCacheRefreshListener)
        .start(popularReviewRankingStep)
        .next(popularReviewCleanupStep)
        .build();
  }

  @Bean
  public Step popularReviewRankingStep(
      JobRepository jobRepository,
      PlatformTransactionManager transactionManager,
      BatchJobProperties properties,
      JdbcCursorItemReader<RankedReview> popularReviewReader,
      PopularReviewSnapshotWriter popularReviewWriter,
      BatchMetricsStepListener metricsListener,
      BatchSkipListener skipListener) {
    return new StepBuilder("popularReviewRankingStep", jobRepository)
        .<RankedReview, PopularReviewRow>chunk(properties.chunkSize())
        .transactionManager(transactionManager)
        .reader(popularReviewReader)
        .processor(popularReviewProcessor())
        .writer(popularReviewWriter)
        .faultTolerant()
        .retry(TransientDataAccessException.class)
        .retryLimit(properties.retryLimit())
        .skip(BusinessException.class)
        .skipLimit(properties.skipLimit())
        .skipListener(skipListener)
        .listener(popularReviewWriter)
        .listener(SnapshotIds.promotion(PopularReviewSnapshotWriter.WRITTEN_IDS))
        .listener(metricsListener)
        .build();
  }

  @Bean
  @StepScope
  public JdbcCursorItemReader<RankedReview> popularReviewReader(
      DataSource dataSource,
      @Value("#{jobParameters['period']}") String period,
      @Value("#{jobParameters['baseDate']}") LocalDate baseDate) {
    String likeRange = "";
    String commentRange = "";
    if (RankingPeriod.valueOf(period).rangeOf(baseDate) instanceof RankingRange.Between range) {
      likeRange = createdIn("l", range);
      commentRange = createdIn("c", range);
    }

    // 점수(좋아요 0.3 + 댓글 0.7)는 정수 3:7로 비교한다. 동점이면 댓글 수 → 리뷰 id 순
    // 삭제된 리뷰와 취소된 좋아요는 빼고, 논리 삭제된 댓글은 v1.0처럼 센다
    String sql =
        """
        select t.review_id, t.like_count, t.comment_count,
               row_number() over (
                   order by t.like_count * 3 + t.comment_count * 7 desc,
                            t.comment_count desc, t.review_id) as rank_no
        from (select coalesce(l.review_id, c.review_id) as review_id,
                     coalesce(l.like_count, 0) as like_count,
                     coalesce(c.comment_count, 0) as comment_count
              from (select l.review_id, count(*) as like_count
                    from review_likes l
                    join reviews r on r.id = l.review_id
                    where r.deleted_at is null and l.liked %s
                    group by l.review_id) l
              full join (select c.review_id, count(*) as comment_count
                         from comments c
                         join reviews r on r.id = c.review_id
                         where r.deleted_at is null %s
                         group by c.review_id) c on c.review_id = l.review_id
              order by coalesce(l.like_count, 0) * 3 + coalesce(c.comment_count, 0) * 7 desc,
                       coalesce(c.comment_count, 0) desc, 1
              limit %d) t
        order by rank_no
        """
            .formatted(likeRange, commentRange, MAX_RANK);

    return new JdbcCursorItemReaderBuilder<RankedReview>()
        .name("popularReviewReader")
        .dataSource(dataSource)
        .sql(sql)
        .rowMapper(
            (rs, rowNum) ->
                new RankedReview(
                    rs.getObject("review_id", UUID.class),
                    rs.getLong("like_count"),
                    rs.getLong("comment_count"),
                    rs.getLong("rank_no")))
        .build();
  }

  private static String createdIn(String alias, RankingRange.Between range) {
    return "and %1$s.created_at >= '%2$s'::timestamptz and %1$s.created_at < '%3$s'::timestamptz"
        .formatted(alias, range.startAt(), range.endAt());
  }

  private ItemProcessor<RankedReview, PopularReviewRow> popularReviewProcessor() {
    return item ->
        new PopularReviewRow(
            item.reviewId(),
            item.likeCount(),
            item.commentCount(),
            PopularReview.calculateScore(item.likeCount(), item.commentCount()),
            item.rank());
  }

  @Bean
  @StepScope
  public PopularReviewSnapshotWriter popularReviewWriter(
      JdbcTemplate jdbcTemplate,
      DomainEventPublisher publisher,
      @Value("#{jobParameters['period']}") String period) {
    return new PopularReviewSnapshotWriter(jdbcTemplate, publisher, RankingPeriod.valueOf(period));
  }

  @Bean
  public Step popularReviewCleanupStep(
      JobRepository jobRepository,
      PlatformTransactionManager transactionManager,
      JdbcTemplate jdbcTemplate) {
    return new StepBuilder("popularReviewCleanupStep", jobRepository)
        .tasklet(
            (contribution, chunkContext) -> {
              JobExecution job = chunkContext.getStepContext().getStepExecution().getJobExecution();
              UUID[] written =
                  SnapshotIds.read(
                      job.getExecutionContext(), PopularReviewSnapshotWriter.WRITTEN_IDS);
              String period = job.getJobParameters().getString("period");
              int deleted =
                  jdbcTemplate.update(
                      "delete from popular_reviews where period = ? and review_id <> all(?)",
                      ps -> {
                        ps.setString(1, period);
                        ps.setArray(2, ps.getConnection().createArrayOf("uuid", written));
                      });
              log.info("인기 리뷰 순위 밖 행 정리. period={}, deleted={}", period, deleted);
              return RepeatStatus.FINISHED;
            },
            transactionManager)
        .build();
  }

  @Bean
  public JobExecutionListener popularReviewCacheRefreshListener(
      CacheInvalidation cacheInvalidation, PopularReviewUseCase popularReviewUseCase) {
    return new JobExecutionListener() {
      @Override
      public void afterJob(JobExecution execution) {
        if (execution.getStatus() != BatchStatus.COMPLETED) {
          return;
        }
        RankingPeriod period =
            RankingPeriod.valueOf(execution.getJobParameters().getString("period"));
        cacheInvalidation.refresh(
            CacheRegion.POPULAR_REVIEWS,
            period + ":",
            () ->
                popularReviewUseCase.searchPopularReviewsByPagination(
                    new PopularReviewSearchCondition(
                        period, Direction.DESC, null, null, MAX_RANK)));
      }
    };
  }
}
