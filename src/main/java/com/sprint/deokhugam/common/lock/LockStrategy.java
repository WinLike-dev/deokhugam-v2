package com.sprint.deokhugam.common.lock;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// 설정 값과 메트릭 태그는 kebab-case를 쓴다 (optimistic-retry, pessimistic, redisson)
@Getter
@RequiredArgsConstructor
public enum LockStrategy {
  OPTIMISTIC_RETRY("optimistic-retry"),
  PESSIMISTIC("pessimistic"),
  REDISSON("redisson");

  private final String tag;
}
