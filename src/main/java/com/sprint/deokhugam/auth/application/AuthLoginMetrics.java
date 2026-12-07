package com.sprint.deokhugam.auth.application;

import com.sprint.deokhugam.user.domain.SocialProvider;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AuthLoginMetrics {

  private final MeterRegistry meterRegistry;

  public void recordLocal(boolean success) {
    record("local", success);
  }

  public void recordOAuth2(SocialProvider provider, boolean success) {
    record("oauth_" + (provider == null ? "unknown" : provider.getRegistrationId()), success);
  }

  private void record(String type, boolean success) {
    meterRegistry
        .counter("deokhugam.auth.login", "type", type, "result", success ? "success" : "fail")
        .increment();
  }
}
