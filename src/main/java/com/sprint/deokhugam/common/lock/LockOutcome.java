package com.sprint.deokhugam.common.lock;

import java.util.Locale;

public enum LockOutcome {
  ACQUIRED,
  RETRY,
  RETRY_EXHAUSTED,
  TIMEOUT,
  ERROR;

  public String tag() {
    return name().toLowerCase(Locale.ROOT);
  }
}
