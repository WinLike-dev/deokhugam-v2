package com.sprint.deokhugam.auth.adapter.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.auth.domain.AuthPrincipal;
import com.sprint.deokhugam.auth.domain.TokenPair;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.user.domain.Role;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NimbusJwtTokenProviderTest {

  private static final String SECRET = "deokhugam-unit-test-jwt-secret-key-at-least-32-bytes";

  private NimbusJwtTokenProvider provider(Duration accessTtl, Duration refreshTtl) {
    return new NimbusJwtTokenProvider(
        new JwtProperties(SECRET, "deokhugam", accessTtl, refreshTtl, false));
  }

  @Test
  @DisplayName("발급한 Access Token을 파싱하면 userId·email·role이 복원된다")
  void issueAndParseAccessToken() {
    NimbusJwtTokenProvider provider = provider(Duration.ofMinutes(15), Duration.ofDays(7));
    AuthPrincipal principal =
        new AuthPrincipal(UUID.randomUUID(), "reader@deokhugam.local", Role.USER);

    TokenPair pair = provider.issueTokenPair(principal, UUID.randomUUID().toString());
    AuthPrincipal parsed = provider.parseAccessToken(pair.accessToken());

    assertThat(parsed).isEqualTo(principal);
    assertThat(pair.accessExpiresInSeconds()).isEqualTo(900L);
    assertThat(pair.refreshExpiresInSeconds()).isEqualTo(7 * 86400L);
  }

  @Test
  @DisplayName("Refresh Token을 Access Token으로 제출하면 AUTH_INVALID_TOKEN을 던진다")
  void rejectRefreshTokenAsAccessToken() {
    NimbusJwtTokenProvider provider = provider(Duration.ofMinutes(15), Duration.ofDays(7));
    AuthPrincipal principal =
        new AuthPrincipal(UUID.randomUUID(), "reader@deokhugam.local", Role.USER);
    TokenPair pair = provider.issueTokenPair(principal, UUID.randomUUID().toString());

    assertThatThrownBy(() -> provider.parseAccessToken(pair.refreshToken()))
        .isInstanceOf(BusinessException.class)
        .extracting(e -> ((BusinessException) e).getErrorCode())
        .isEqualTo(AuthErrorCode.INVALID_TOKEN);
  }

  @Test
  @DisplayName("서명이 위조된 토큰은 AUTH_INVALID_TOKEN을 던진다")
  void rejectTamperedToken() {
    NimbusJwtTokenProvider provider = provider(Duration.ofMinutes(15), Duration.ofDays(7));
    AuthPrincipal principal =
        new AuthPrincipal(UUID.randomUUID(), "reader@deokhugam.local", Role.ADMIN);
    TokenPair pair = provider.issueTokenPair(principal, UUID.randomUUID().toString());
    String tampered = pair.accessToken().substring(0, pair.accessToken().length() - 3) + "xxx";

    assertThatThrownBy(() -> provider.parseAccessToken(tampered))
        .isInstanceOf(BusinessException.class)
        .extracting(e -> ((BusinessException) e).getErrorCode())
        .isEqualTo(AuthErrorCode.INVALID_TOKEN);
  }

  @Test
  @DisplayName("32바이트 미만 시크릿은 생성 시점에 거부한다")
  void rejectShortSecret() {
    JwtProperties props =
        new JwtProperties(
            "too-short", "deokhugam", Duration.ofMinutes(15), Duration.ofDays(7), false);

    assertThatThrownBy(() -> new NimbusJwtTokenProvider(props))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
