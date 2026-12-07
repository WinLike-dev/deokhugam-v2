package com.sprint.deokhugam.common.batch;

import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.listener.SkipListener;
import org.springframework.stereotype.Component;

// 건너뛴 항목은 개수만 지표로 남기고(BatchMetricsStepListener) 내용은 로그로 남긴다
@Slf4j
@Component
public class BatchSkipListener implements SkipListener<Object, Object> {

  @Override
  public void onSkipInRead(Throwable t) {
    log.warn("배치 읽기 건너뜀", t);
  }

  @Override
  public void onSkipInProcess(Object item, Throwable t) {
    log.warn("배치 처리 건너뜀. item={}", item, t);
  }

  @Override
  public void onSkipInWrite(Object item, Throwable t) {
    log.warn("배치 쓰기 건너뜀. item={}", item, t);
  }
}
