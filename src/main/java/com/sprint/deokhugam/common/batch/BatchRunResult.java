package com.sprint.deokhugam.common.batch;

import com.sprint.deokhugam.common.ranking.RankingPeriod;
import java.time.LocalDate;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.StepExecution;

public record BatchRunResult(
    Long executionId,
    String jobName,
    RankingPeriod period,
    LocalDate baseDate,
    Long runId,
    String status,
    String exitCode,
    long readCount,
    long writeCount,
    long skipCount,
    String cutoff) {

  static BatchRunResult of(
      JobExecution execution, RankingPeriod period, LocalDate baseDate, Long runId, String cutoff) {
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
        period,
        baseDate,
        runId,
        execution.getStatus().name(),
        execution.getExitStatus().getExitCode(),
        read,
        write,
        skip,
        cutoff);
  }
}
