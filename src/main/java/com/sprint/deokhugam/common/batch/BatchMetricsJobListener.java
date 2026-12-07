package com.sprint.deokhugam.common.batch;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.stereotype.Component;

// Prometheus에서 deokhugam_batch_job_duration_seconds{job,status}로 노출된다
@Component
@RequiredArgsConstructor
public class BatchMetricsJobListener implements JobExecutionListener {

  static final String DURATION = "deokhugam.batch.job.duration";

  private final MeterRegistry registry;

  @Override
  public void afterJob(JobExecution execution) {
    LocalDateTime start = execution.getStartTime();
    if (start == null) {
      return;
    }
    LocalDateTime end =
        execution.getEndTime() == null ? LocalDateTime.now() : execution.getEndTime();
    Timer.builder(DURATION)
        .tag("job", execution.getJobInstance().getJobName())
        .tag("status", execution.getStatus().name())
        .register(registry)
        .record(Duration.between(start, end));
  }
}
