package com.sprint.deokhugam.common.search;

import com.sprint.deokhugam.common.batch.BatchRunResult;
import com.sprint.deokhugam.common.batch.BatchScheduleLock;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.JobRestartException;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.stereotype.Component;

// 관리자가 필요할 때마다 재색인을 반복 실행한다. runId가 없으면 현재 시각으로 새 실행을 만든다
@Component
@RequiredArgsConstructor
public class SearchReindexBatchRunner {

  public static final String BOOK_REINDEX_JOB = "bookReindexJob";
  public static final String REVIEW_REINDEX_JOB = "reviewReindexJob";
  private static final Set<String> JOBS = Set.of(BOOK_REINDEX_JOB, REVIEW_REINDEX_JOB);

  private final JobOperator jobOperator;
  private final Map<String, Job> jobs;
  private final BatchScheduleLock lock;

  public boolean supports(String jobName) {
    return JOBS.contains(jobName);
  }

  public BatchRunResult runManually(String jobName, Long runId) {
    if (!supports(jobName)) {
      throw new BusinessException(CommonErrorCode.NOT_FOUND, "실행할 수 없는 배치입니다. job=" + jobName);
    }
    long id = runId == null ? System.currentTimeMillis() : runId;
    JobParameters parameters = new JobParametersBuilder().addLong("runId", id).toJobParameters();
    BatchRunResult[] result = new BatchRunResult[1];
    boolean ran = lock.tryRun(jobName, Duration.ZERO, () -> result[0] = start(jobName, parameters));
    if (!ran) {
      throw new BusinessException(CommonErrorCode.CONFLICT, "같은 배치가 실행 중입니다. job=" + jobName);
    }
    return result[0];
  }

  private BatchRunResult start(String jobName, JobParameters parameters) {
    try {
      JobExecution execution = jobOperator.start(jobs.get(jobName), parameters);
      long read = 0;
      long write = 0;
      long skip = 0;
      for (StepExecution step : execution.getStepExecutions()) {
        read += step.getReadCount();
        write += step.getWriteCount();
        skip += step.getSkipCount();
      }
      return new BatchRunResult(
          execution.getId(),
          execution.getJobInstance().getJobName(),
          null,
          null,
          parameters.getLong("runId"),
          execution.getStatus().name(),
          execution.getExitStatus().getExitCode(),
          read,
          write,
          skip,
          null);
    } catch (JobInstanceAlreadyCompleteException e) {
      throw new BusinessException(
          CommonErrorCode.CONFLICT,
          "이미 완료된 실행입니다. 새 runId로 실행하세요. runId=" + parameters.getLong("runId"),
          e);
    } catch (JobRestartException e) {
      throw new BusinessException(
          CommonErrorCode.CONFLICT,
          "재색인은 이어서 실행할 수 없습니다. 새 runId로 실행하세요. runId=" + parameters.getLong("runId"),
          e);
    } catch (JobExecutionAlreadyRunningException e) {
      throw new BusinessException(CommonErrorCode.CONFLICT, e.getMessage(), e);
    } catch (InvalidJobParametersException e) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT, e.getMessage(), e);
    }
  }
}
