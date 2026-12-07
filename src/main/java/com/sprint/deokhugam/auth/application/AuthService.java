package com.sprint.deokhugam.auth.application;

import com.sprint.deokhugam.auth.adapter.jwt.JwtProperties;
import com.sprint.deokhugam.auth.application.dto.LoginResult;
import com.sprint.deokhugam.auth.application.provided.AuthUseCase;
import com.sprint.deokhugam.auth.application.required.OAuth2CodeStorePort;
import com.sprint.deokhugam.auth.application.required.OAuth2CodeStorePort.OAuth2Code;
import com.sprint.deokhugam.auth.application.required.TokenProviderPort;
import com.sprint.deokhugam.auth.application.required.TokenStorePort;
import com.sprint.deokhugam.auth.application.required.TokenStorePort.RotateResult;
import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.auth.domain.AuthPrincipal;
import com.sprint.deokhugam.auth.domain.ParsedAccessToken;
import com.sprint.deokhugam.auth.domain.ParsedRefreshToken;
import com.sprint.deokhugam.auth.domain.TokenPair;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.user.application.dto.query.LoginUserQuery;
import com.sprint.deokhugam.user.application.dto.result.UserResult;
import com.sprint.deokhugam.user.application.provided.query.UserFinder;
import com.sprint.deokhugam.user.application.provided.query.UserLogin;
import com.sprint.deokhugam.user.domain.SocialProvider;
import com.sprint.deokhugam.user.domain.exception.UserErrorCode;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService implements AuthUseCase {

  private static final String REUSE_METRIC = "deokhugam.auth.token.reuse_detected";

  private final UserLogin userLogin;
  private final UserFinder userFinder;
  private final TokenProviderPort tokenProviderPort;
  private final TokenStorePort tokenStorePort;
  private final OAuth2CodeStorePort oauth2CodeStore;
  private final JwtProperties jwtProperties;
  private final MeterRegistry meterRegistry;
  private final AuthLoginMetrics loginMetrics;

  @Override
  public LoginResult login(String email, String password) {
    try {
      UserResult user = userLogin.login(new LoginUserQuery(email, password));
      LoginResult result = issueLoginTokens(user);
      loginMetrics.recordLocal(true);
      return result;
    } catch (RuntimeException e) {
      loginMetrics.recordLocal(false);
      throw e;
    }
  }

  @Override
  public LoginResult exchangeOAuth2Code(String code) {
    SocialProvider provider = null;
    try {
      OAuth2Code loginCode =
          oauth2CodeStore
              .consumeCode(code)
              .orElseThrow(() -> new BusinessException(AuthErrorCode.OAUTH2_INVALID_CODE));
      provider = loginCode.provider();
      LoginResult result = issueLoginTokens(findActiveUserForOAuth2(loginCode.userId()));
      loginMetrics.recordOAuth2(provider, true);
      return result;
    } catch (RuntimeException e) {
      loginMetrics.recordOAuth2(provider, false);
      throw e;
    }
  }

  private LoginResult issueLoginTokens(UserResult user) {
    AuthPrincipal principal = new AuthPrincipal(user.id(), user.email(), user.role());
    String familyId = UUID.randomUUID().toString();
    TokenPair tokens = tokenProviderPort.issueTokenPair(principal, familyId);
    tokenStorePort.saveRefreshToken(
        user.id(),
        familyId,
        tokens.refreshJti(),
        Duration.ofSeconds(tokens.refreshExpiresInSeconds()));
    return new LoginResult(user, tokens);
  }

  @Override
  public LoginResult reissue(String refreshToken) {
    if (refreshToken == null || refreshToken.isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "Refresh 토큰이 없습니다.");
    }
    ParsedRefreshToken parsed = tokenProviderPort.parseRefreshToken(refreshToken);
    UserResult user = findActiveUserForReissue(parsed.principal().userId());
    AuthPrincipal freshPrincipal = new AuthPrincipal(user.id(), user.email(), user.role());

    TokenPair nextTokens = tokenProviderPort.issueTokenPair(freshPrincipal, parsed.familyId());
    Duration oldRemaining = Duration.between(Instant.now(), parsed.expiresAt());

    RotateResult result =
        tokenStorePort.rotateRefreshToken(
            user.id(),
            parsed.familyId(),
            parsed.jti(),
            nextTokens.refreshJti(),
            Duration.ofSeconds(nextTokens.refreshExpiresInSeconds()),
            oldRemaining);

    if (result == RotateResult.REUSE_DETECTED) {
      meterRegistry.counter(REUSE_METRIC).increment();
      log.warn(
          "event=TOKEN_REUSE_DETECTED userId={} tokenFamilyId={} jti={}",
          user.id(),
          parsed.familyId(),
          parsed.jti());
      throw new BusinessException(AuthErrorCode.TOKEN_REUSE_DETECTED);
    }
    if (result != RotateResult.ROTATED) {
      throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "유효하지 않은 Refresh 세션입니다.");
    }

    return new LoginResult(user, nextTokens);
  }

  @Override
  public void logout(String rawAccessToken, String rawRefreshToken) {
    blacklistIfValid(rawAccessToken);
    if (rawRefreshToken != null && !rawRefreshToken.isBlank()) {
      try {
        ParsedRefreshToken parsed = tokenProviderPort.parseRefreshToken(rawRefreshToken);
        tokenStorePort.revokeFamily(parsed.principal().userId(), parsed.familyId());
      } catch (BusinessException ignored) {
        // 이미 만료되거나 잘못된 쿠키는 정리만 진행한다
      }
    }
  }

  @Override
  public void revokeAllSessions(UUID userId, String rawAccessToken) {
    blacklistIfValid(rawAccessToken);
    tokenStorePort.revokeAllUserSessions(userId, jwtProperties.accessExpiration());
  }

  private UserResult findActiveUserForReissue(UUID userId) {
    try {
      return userFinder.getUserDetail(userId);
    } catch (BusinessException e) {
      throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "활성 사용자가 아닙니다.", e);
    }
  }

  private UserResult findActiveUserForOAuth2(UUID userId) {
    try {
      return userFinder.getUserDetail(userId);
    } catch (BusinessException e) {
      if (e.getErrorCode() == UserErrorCode.NOT_FOUND) {
        throw new BusinessException(AuthErrorCode.OAUTH2_WITHDRAWN_ACCOUNT, e);
      }
      throw e;
    }
  }

  private void blacklistIfValid(String rawAccessToken) {
    if (rawAccessToken == null || rawAccessToken.isBlank()) {
      return;
    }
    try {
      ParsedAccessToken parsed = tokenProviderPort.parseAccessToken(rawAccessToken);
      Duration remaining = Duration.between(Instant.now(), parsed.expiresAt());
      tokenStorePort.blacklistAccessToken(parsed.jti(), remaining);
    } catch (BusinessException ignored) {
      // 만료되었거나 파싱할 수 없는 Access Token은 블랙리스트 등록이 불필요하다
    }
  }
}
