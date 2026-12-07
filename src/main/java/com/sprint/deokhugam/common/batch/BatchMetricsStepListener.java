package com.sprint.deokhugam.common.batch;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.stereotype.Component;

// Prometheus에서 deokhugam_batch_items_total{job,step,type=read|write|skip}로 노출된다
@Component
@RequiredArgsConstructor
public class BatchMetricsStepListener implements StepExecutionListener {

  static final String ITEMS = "deokhugam.batch.items";

  private final MeterRegistry registry;

  @Override
  public ExitStatus afterStep(StepExecution execution) {
    count(execution, "read", execution.getReadCount());
    count(execution, "write", execution.getWriteCount());
    count(execution, "skip", execution.getSkipCount());
    return null;
  }

  private void count(StepExecution execution, String type, long amount) {
    Counter.builder(ITEMS)
        .tag("job", execution.getJobExecution().getJobInstance().getJobName())
        .tag("step", execution.getStepName())
        .tag("type", type)
        .register(registry)
        .increment(amount);
  }
}
