package com.sprint.deokhugam.user.adapter.batch;

import com.sprint.deokhugam.common.batch.BatchJdbcSavepoint;
import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.BatchMetricsJobListener;
import com.sprint.deokhugam.common.batch.BatchMetricsStepListener;
import com.sprint.deokhugam.common.batch.BatchSkipListener;
import com.sprint.deokhugam.common.batch.KeysetItemReader;
import com.sprint.deokhugam.common.batch.MaintenanceBatchRunner;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.user.adapter.persistence.UserRankingStatsConverter;
import com.sprint.deokhugam.user.application.PowerUserCacheRefresh;
import com.sprint.deokhugam.user.domain.ranking.PeriodStats;
import com.sprint.deokhugam.user.domain.ranking.UserRankingStats;
import java.time.LocalDate;
import java.util.UUID;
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
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class PowerUserBatchConfig {

  @Bean
  public Job powerUserCloseJob(
      JobRepository repository,
      Step powerUserCloseStep,
      BatchMetricsJobListener metrics,
      PowerUserCacheRefresh cacheRefresh) {
    return new JobBuilder(MaintenanceBatchRunner.POWER_USER_CLOSE_JOB, repository)
        .validator(
            new DefaultJobParametersValidator(new String[] {"targetDate"}, new String[] {"runId"}))
        .listener(metrics)
        .listener(
            new JobExecutionListener() {
              @Override
              public void afterJob(JobExecution execution) {
                if (execution.getStatus() == BatchStatus.COMPLETED) {
                  cacheRefresh.refresh();
                }
              }
            })
        .start(powerUserCloseStep)
        .build();
  }

  @Bean
  public Step powerUserCloseStep(
      JobRepository repository,
      PlatformTransactionManager transactionManager,
      BatchJobProperties properties,
      KeysetItemReader<RankingRow> powerUserCloseReader,
      ItemProcessor<RankingRow, ClosedRanking> powerUserCloseProcessor,
      ItemWriter<ClosedRanking> powerUserCloseWriter,
      BatchMetricsStepListener metrics,
      BatchSkipListener skips) {
    return new StepBuilder("powerUserCloseStep", repository)
        .<RankingRow, ClosedRanking>chunk(properties.chunkSize())
        .transactionManager(transactionManager)
        .reader(powerUserCloseReader)
        .processor(powerUserCloseProcessor)
        .writer(powerUserCloseWriter)
        .faultTolerant()
        .retry(TransientDataAccessException.class)
        .retryLimit(properties.retryLimit())
        .skip(BusinessException.class)
        .skipLimit(properties.skipLimit())
        .skipListener(skips)
        .listener(metrics)
        .build();
  }

  @Bean
  @StepScope
  public KeysetItemReader<RankingRow> powerUserCloseReader(
      NamedParameterJdbcTemplate jdbc,
      BatchJdbcSavepoint savepoint,
      BatchJobProperties properties,
      @Value("#{jobParameters['targetDate']}") LocalDate targetDate) {
    return new KeysetItemReader<>(
        lastId ->
            savepoint.execute(
                () ->
                    jdbc.query(
                        """
                        select id, ranking_stats
                        from users
                        where deleted_at is null
                          and (ranking_published_on is null or ranking_published_on < :targetDate)
                          %s
                        order by id
                        limit :pageSize
                        for no key update
                        """
                            .formatted(lastId == null ? "" : "and id > :lastId"),
                        new MapSqlParameterSource("lastId", lastId)
                            .addValue("targetDate", targetDate)
                            .addValue("pageSize", properties.chunkSize()),
                        (rs, row) ->
                            new RankingRow(
                                rs.getObject("id", UUID.class), rs.getString("ranking_stats")))),
        RankingRow::id);
  }

  @Bean
  @StepScope
  public ItemProcessor<RankingRow, ClosedRanking> powerUserCloseProcessor(
      JsonMapper mapper, @Value("#{jobParameters['targetDate']}") LocalDate targetDate) {
    UserRankingStatsConverter converter = new UserRankingStatsConverter(mapper);
    return row -> {
      UserRankingStats stats = converter.convertToEntityAttribute(row.stats());
      if (stats == null) {
        stats = UserRankingStats.empty(targetDate);
      }
      UserRankingStats closed = stats.close(targetDate);
      return new ClosedRanking(
          row.id(), converter.convertToDatabaseColumn(closed), closed.published());
    };
  }

  @Bean
  @StepScope
  public ItemWriter<ClosedRanking> powerUserCloseWriter(
      NamedParameterJdbcTemplate jdbc,
      BatchJdbcSavepoint savepoint,
      KeysetItemReader<RankingRow> powerUserCloseReader,
      @Value("#{jobParameters['targetDate']}") LocalDate targetDate) {
    return chunk -> {
      if (chunk.isEmpty()) {
        return;
      }
      SqlParameterSource[] rows =
          chunk.getItems().stream()
              .map(
                  row ->
                      new MapSqlParameterSource("id", row.id())
                          .addValue("stats", row.stats())
                          .addValue("daily", row.published().daily().scoreUnits())
                          .addValue("weekly", row.published().weekly().scoreUnits())
                          .addValue("monthly", row.published().monthly().scoreUnits())
                          .addValue("allTime", row.published().allTime().scoreUnits())
                          .addValue("targetDate", targetDate))
              .toArray(SqlParameterSource[]::new);
      savepoint.execute(
          () ->
              jdbc.batchUpdate(
                  """
                  update users
                  set ranking_stats = :stats, ranking_published_on = :targetDate,
                      daily_score = :daily, weekly_score = :weekly, monthly_score = :monthly,
                      all_time_score = :allTime, updated_at = now()
                  where id = :id
                  """,
                  rows));
      powerUserCloseReader.writtenThrough(chunk.getItems().getLast().id());
    };
  }

  record RankingRow(UUID id, String stats) {}

  record ClosedRanking(UUID id, String stats, PeriodStats published) {}
}
