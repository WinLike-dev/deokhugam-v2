package com.sprint.deokhugam.user.adapter.batch;

import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.BatchMetricsJobListener;
import com.sprint.deokhugam.common.batch.BatchMetricsStepListener;
import com.sprint.deokhugam.common.batch.BatchSkipListener;
import com.sprint.deokhugam.common.batch.KeysetItemReader;
import com.sprint.deokhugam.common.batch.MaintenanceBatchRunner;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.user.application.UserDeletionService;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.DefaultJobParametersValidator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.item.support.CompositeItemStream;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
public class AccountPurgeBatchConfig {

  @Bean
  public Job accountPurgeJob(
      JobRepository repository, Step accountPurgeStep, BatchMetricsJobListener metrics) {
    return new JobBuilder(MaintenanceBatchRunner.ACCOUNT_PURGE_JOB, repository)
        .validator(
            new DefaultJobParametersValidator(new String[] {"cutoff"}, new String[] {"runId"}))
        .listener(metrics)
        .start(accountPurgeStep)
        .build();
  }

  @Bean
  @SuppressWarnings("removal")
  public Step accountPurgeStep(
      JobRepository repository,
      PlatformTransactionManager transactionManager,
      BatchJobProperties properties,
      @Qualifier("accountPurgeReader") KeysetItemReader<UUID> accountPurgeReader,
      @Qualifier("accountPurgeWriter") ItemWriter<UUID> accountPurgeWriter,
      BatchMetricsStepListener metrics,
      BatchSkipListener skips) {
    // JPA 삭제가 실패하면 영속성 컨텍스트와 트랜잭션을 새로 열어 재시도한다
    // 삭제된 행이 조회에서 빠지므로 청크 내 행 번호 대신 마지막으로 쓴 ID를 저장한다
    CompositeItemStream checkpoint = new CompositeItemStream();
    checkpoint.register(accountPurgeReader);
    return new StepBuilder("accountPurgeStep", repository)
            .<UUID, UUID>chunk(properties.purgeChunkSize(), transactionManager)
            .reader(accountPurgeReader::read)
            .stream(checkpoint)
            .writer(accountPurgeWriter)
            .faultTolerant()
            .retry(TransientDataAccessException.class)
            .retryLimit(properties.retryLimit())
            .skip(BusinessException.class)
            .skipLimit(properties.skipLimit())
            .listener(skips)
            .listener(metrics)
            .build();
  }

  @Bean
  @StepScope
  public KeysetItemReader<UUID> accountPurgeReader(
      NamedParameterJdbcTemplate jdbc,
      BatchJobProperties properties,
      @Value("#{jobParameters['cutoff']}") String cutoff) {
    var boundary = Instant.parse(cutoff).atOffset(ZoneOffset.UTC);
    return new KeysetItemReader<>(
        lastId ->
            jdbc.query(
                """
                select id from users
                where deleted_at is not null and deleted_at <= :cutoff %s
                order by id
                limit :pageSize
                """
                    .formatted(lastId == null ? "" : "and id > :lastId"),
                new MapSqlParameterSource("lastId", lastId)
                    .addValue("cutoff", boundary)
                    .addValue("pageSize", properties.purgeChunkSize()),
                (rs, row) -> rs.getObject("id", UUID.class)),
        id -> id);
  }

  @Bean
  public ItemWriter<UUID> accountPurgeWriter(
      UserDeletionService deletionService,
      EntityManager entityManager,
      @Qualifier("accountPurgeReader") KeysetItemReader<UUID> accountPurgeReader) {
    return chunk -> {
      if (chunk.isEmpty()) {
        return;
      }
      for (UUID id : chunk.getItems()) {
        deletionService.hardDelete(id);
      }
      entityManager.flush();
      accountPurgeReader.writtenThrough(chunk.getItems().getLast());
    };
  }
}
