package com.sprint.deokhugam.auth.application;

import com.sprint.deokhugam.auth.application.dto.LoginResult;
import com.sprint.deokhugam.auth.application.provided.AuthUseCase;
import com.sprint.deokhugam.auth.application.required.TokenProviderPort;
import com.sprint.deokhugam.auth.domain.AuthPrincipal;
import com.sprint.deokhugam.auth.domain.TokenPair;
import com.sprint.deokhugam.user.application.dto.query.LoginUserQuery;
import com.sprint.deokhugam.user.application.dto.result.UserResult;
import com.sprint.deokhugam.user.application.provided.query.UserLogin;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AuthService implements AuthUseCase {

  private static final String LOGIN_METRIC = "deokhugam.auth.login";

  private final UserLogin userLogin;
  private final TokenProviderPort tokenProviderPort;
  private final MeterRegistry meterRegistry;

  @Override
  public LoginResult login(String email, String password) {
    try {
      UserResult user = userLogin.login(new LoginUserQuery(email, password));
      AuthPrincipal principal = new AuthPrincipal(user.id(), user.email(), user.role());
      TokenPair tokens = tokenProviderPort.issueTokenPair(principal, UUID.randomUUID().toString());
      recordLogin("local", "success");
      return new LoginResult(user, tokens);
    } catch (RuntimeException e) {
      recordLogin("local", "fail");
      throw e;
    }
  }

  private void recordLogin(String type, String result) {
    meterRegistry.counter(LOGIN_METRIC, "type", type, "result", result).increment();
  }
}
