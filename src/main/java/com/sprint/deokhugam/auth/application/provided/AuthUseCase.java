package com.sprint.deokhugam.auth.application.provided;

import com.sprint.deokhugam.auth.application.dto.LoginResult;
import java.util.UUID;

public interface AuthUseCase {

  LoginResult login(String email, String password);

  LoginResult exchangeOAuth2Code(String code);

  LoginResult reissue(String refreshToken);

  void logout(String rawAccessToken, String rawRefreshToken);

  void revokeAllSessions(UUID userId, String rawAccessToken);
}
