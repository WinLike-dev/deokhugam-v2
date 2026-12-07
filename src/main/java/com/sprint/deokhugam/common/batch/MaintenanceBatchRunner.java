package com.sprint.deokhugam.common.batch;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.JobRestartException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(RetentionProperties.class)
public class MaintenanceBatchRunner {

  public static final String POWER_USER_CLOSE_JOB = "powerUserCloseJob";
  public static final String ACCOUNT_PURGE_JOB = "accountPurgeJob";
  public static final String NOTIFICATION_CLEANUP_JOB = "notificationCleanupJob";
  private static final Set<String> JOB_NAMES =
      Set.of(POWER_USER_CLOSE_JOB, ACCOUNT_PURGE_JOB, NOTIFICATION_CLEANUP_JOB);

  private final JobOperator jobOperator;
  private final JobRepository jobRepository;
  private final Map<String, Job> jobs;
  private final BatchScheduleLock lock;
  private final BatchJobProperties properties;
  private final RetentionProperties retention;

  public boolean supports(String jobName) {
    return JOB_NAMES.contains(jobName);
  }

  public void closePowerUsersScheduled(LocalDate targetDate) {
    runScheduled(POWER_USER_CLOSE_JOB, parameters(targetDate, null, null));
  }

  public void cleanupScheduled(String jobName, Instant scheduledAt) {
    runScheduled(jobName, parameters(null, cutoff(jobName, scheduledAt), null));
  }

  public BatchRunResult runManually(
      String jobName, LocalDate targetDate, Instant cutoff, Long runId) {
    LocalDate date = null;
    Instant boundary = null;
    if (POWER_USER_CLOSE_JOB.equals(jobName)) {
      date = targetDate == null ? LocalDate.now(RankingPeriod.ZONE) : targetDate;
      if (date.isAfter(LocalDate.now(RankingPeriod.ZONE))) {
        throw new BusinessException(CommonErrorCode.INVALID_INPUT, "미래 날짜는 마감할 수 없습니다.");
      }
    } else {
      boundary = cutoff == null ? cutoff(jobName, Instant.now()) : cutoff;
    }

    BatchRunResult[] result = new BatchRunResult[1];
    JobParameters parameters = parameters(date, boundary, runId);
    if (!lock.tryRun(jobName, Duration.ZERO, () -> result[0] = start(jobName, parameters))) {
      throw new BusinessException(CommonErrorCode.CONFLICT, "같은 배치가 실행 중입니다. job=" + jobName);
    }
    return result[0];
  }

  private void runScheduled(String jobName, JobParameters parameters) {
    try {
      lock.tryRun(
          jobName,
          properties.scheduleLockAtLeast(),
          () -> {
            JobExecution last = jobRepository.getLastJobExecution(jobName, parameters);
            if (last == null || last.getStatus() != BatchStatus.COMPLETED) {
              start(jobName, parameters);
            }
          });
    } catch (RuntimeException e) {
      log.error("배치 실행 실패. job={}, parameters={}", jobName, parameters, e);
    }
  }

  private BatchRunResult start(String jobName, JobParameters parameters) {
    try {
      return BatchRunResult.of(
          jobOperator.start(jobs.get(jobName), parameters),
          null,
          parameters.getLocalDate("targetDate"),
          parameters.getLong("runId"),
          parameters.getString("cutoff"));
    } catch (JobInstanceAlreadyCompleteException e) {
      throw new BusinessException(CommonErrorCode.CONFLICT, "이미 완료된 실행입니다. job=" + jobName, e);
    } catch (JobExecutionAlreadyRunningException | JobRestartException e) {
      throw new BusinessException(CommonErrorCode.CONFLICT, e.getMessage(), e);
    } catch (InvalidJobParametersException e) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT, e.getMessage(), e);
    }
  }

  private Instant cutoff(String jobName, Instant asOf) {
    Duration duration =
        ACCOUNT_PURGE_JOB.equals(jobName)
            ? retention.withdrawnUser()
            : retention.confirmedNotification();
    return asOf.minus(duration);
  }

  private static JobParameters parameters(LocalDate targetDate, Instant cutoff, Long runId) {
    JobParametersBuilder builder = new JobParametersBuilder();
    if (targetDate != null) {
      builder.addLocalDate("targetDate", targetDate);
    }
    if (cutoff != null) {
      builder.addString("cutoff", cutoff.toString());
    }
    if (runId != null) {
      builder.addLong("runId", runId);
    }
    return builder.toJobParameters();
  }
}
