package com.sprint.deokhugam.notification.adapter.batch;

import com.sprint.deokhugam.common.batch.BatchJdbcSavepoint;
import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.BatchMetricsJobListener;
import com.sprint.deokhugam.common.batch.BatchMetricsStepListener;
import com.sprint.deokhugam.common.batch.BatchSkipListener;
import com.sprint.deokhugam.common.batch.KeysetItemReader;
import com.sprint.deokhugam.common.batch.MaintenanceBatchRunner;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.DefaultJobParametersValidator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
public class NotificationBatchConfig {

  @Bean
  public Job notificationCleanupJob(
      JobRepository repository, Step notificationCleanupStep, BatchMetricsJobListener metrics) {
    return new JobBuilder(MaintenanceBatchRunner.NOTIFICATION_CLEANUP_JOB, repository)
        .validator(
            new DefaultJobParametersValidator(new String[] {"cutoff"}, new String[] {"runId"}))
        .listener(metrics)
        .start(notificationCleanupStep)
        .build();
  }

  @Bean
  public Step notificationCleanupStep(
      JobRepository repository,
      PlatformTransactionManager transactionManager,
      BatchJobProperties properties,
      @Qualifier("notificationCleanupReader") KeysetItemReader<UUID> notificationCleanupReader,
      @Qualifier("notificationCleanupWriter") ItemWriter<UUID> notificationCleanupWriter,
      BatchMetricsStepListener metrics,
      BatchSkipListener skips) {
    return new StepBuilder("notificationCleanupStep", repository)
        .<UUID, UUID>chunk(properties.chunkSize())
        .transactionManager(transactionManager)
        .reader(notificationCleanupReader)
        .writer(notificationCleanupWriter)
        .faultTolerant()
        .retry(TransientDataAccessException.class)
        .retryLimit(properties.retryLimit())
        .skip(DataIntegrityViolationException.class)
        .skipLimit(properties.skipLimit())
        .skipListener(skips)
        .listener(metrics)
        .build();
  }

  @Bean
  @StepScope
  public KeysetItemReader<UUID> notificationCleanupReader(
      NamedParameterJdbcTemplate jdbc,
      BatchJdbcSavepoint savepoint,
      BatchJobProperties properties,
      @Value("#{jobParameters['cutoff']}") String cutoff) {
    var boundary = Instant.parse(cutoff).atOffset(ZoneOffset.UTC);
    return new KeysetItemReader<>(
        lastId ->
            savepoint.execute(
                () ->
                    jdbc.query(
                        """
                        select id from notifications
                        where confirmed = true and confirmed_at <= :cutoff %s
                        order by id
                        limit :pageSize
                        for update
                        """
                            .formatted(lastId == null ? "" : "and id > :lastId"),
                        new MapSqlParameterSource("lastId", lastId)
                            .addValue("cutoff", boundary)
                            .addValue("pageSize", properties.chunkSize()),
                        (rs, row) -> rs.getObject("id", UUID.class))),
        id -> id);
  }

  @Bean
  public ItemWriter<UUID> notificationCleanupWriter(
      NamedParameterJdbcTemplate jdbc,
      BatchJdbcSavepoint savepoint,
      @Qualifier("notificationCleanupReader") KeysetItemReader<UUID> notificationCleanupReader) {
    return chunk -> {
      if (chunk.isEmpty()) {
        return;
      }
      savepoint.execute(
          () ->
              jdbc.update(
                  "delete from notifications where id in (:ids)", Map.of("ids", chunk.getItems())));
      notificationCleanupReader.writtenThrough(chunk.getItems().getLast());
    };
  }
}
