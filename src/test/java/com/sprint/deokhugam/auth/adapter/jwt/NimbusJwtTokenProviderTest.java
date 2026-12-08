package com.sprint.deokhugam.auth.adapter.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.auth.domain.AuthPrincipal;
import com.sprint.deokhugam.auth.domain.ParsedAccessToken;
import com.sprint.deokhugam.auth.domain.ParsedRefreshToken;
import com.sprint.deokhugam.auth.domain.TokenPair;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.user.domain.Role;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

class NimbusJwtTokenProviderTest {

  private static final String SECRET = "deokhugam-unit-test-jwt-secret-key-at-least-32-bytes";

  private NimbusJwtTokenProvider provider(Duration accessTtl, Duration refreshTtl) {
    return new NimbusJwtTokenProvider(
        new JwtProperties(SECRET, "deokhugam", accessTtl, refreshTtl, false));
  }

  @Test
  @DisplayName("발급한 Access·Refresh Token을 파싱하면 주체·jti·familyId가 복원된다")
  void issueAndParseTokens() {
    NimbusJwtTokenProvider provider = provider(Duration.ofMinutes(15), Duration.ofDays(7));
    AuthPrincipal principal =
        new AuthPrincipal(UUID.randomUUID(), "reader@deokhugam.local", Role.USER);
    String familyId = UUID.randomUUID().toString();

    TokenPair pair = provider.issueTokenPair(principal, familyId);
    ParsedAccessToken access = provider.parseAccessToken(pair.accessToken());
    ParsedRefreshToken refresh = provider.parseRefreshToken(pair.refreshToken());

    assertThat(access.principal()).isEqualTo(principal);
    assertThat(access.jti()).isNotBlank();
    assertThat(refresh.principal()).isEqualTo(principal);
    assertThat(refresh.familyId()).isEqualTo(familyId);
    assertThat(refresh.jti()).isEqualTo(pair.refreshJti());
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
  @DisplayName("Access Token을 Refresh Token으로 제출하면 AUTH_INVALID_TOKEN을 던진다")
  void rejectAccessTokenAsRefreshToken() {
    NimbusJwtTokenProvider provider = provider(Duration.ofMinutes(15), Duration.ofDays(7));
    AuthPrincipal principal =
        new AuthPrincipal(UUID.randomUUID(), "reader@deokhugam.local", Role.USER);
    TokenPair pair = provider.issueTokenPair(principal, UUID.randomUUID().toString());

    assertThatThrownBy(() -> provider.parseRefreshToken(pair.accessToken()))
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

  @Test
  @DisplayName("issuer가 다른 토큰은 AUTH_INVALID_TOKEN을 던진다")
  void rejectWrongIssuer() {
    assertInvalidToken("access", claims("access").issuer("other-issuer").build());
  }

  @Test
  @DisplayName("prod에서는 개발용 예시 시크릿으로 기동하지 않는다")
  void rejectDevelopmentSecretInProduction() {
    JwtProperties props =
        new JwtProperties(
            NimbusJwtTokenProvider.DEV_EXAMPLE_SECRET,
            "deokhugam",
            Duration.ofMinutes(15),
            Duration.ofDays(7),
            true);
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("prod");

    assertThatThrownBy(() -> new NimbusJwtTokenProvider(props, environment))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("dev에서는 개발용 예시 시크릿을 허용한다")
  void allowsDevelopmentSecretInDev() {
    JwtProperties props =
        new JwtProperties(
            NimbusJwtTokenProvider.DEV_EXAMPLE_SECRET,
            "deokhugam",
            Duration.ofMinutes(15),
            Duration.ofDays(7),
            false);
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("dev");

    assertThat(new NimbusJwtTokenProvider(props, environment)).isNotNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {"access", "refresh"})
  @DisplayName("Redis 폐기 TTL이 끝난 만료 토큰은 유예 없이 거부한다")
  void rejectRecentlyExpiredToken(String type) {
    assertInvalidToken(type, claims(type).expiresAt(Instant.now().minusSeconds(1)).build());
  }

  @ParameterizedTest
  @ValueSource(strings = {"jti", "iat", "exp"})
  @DisplayName("폐기 검증에 필요한 클레임이 없으면 거부한다")
  void rejectMissingRevocationClaim(String claim) {
    for (String type : new String[] {"access", "refresh"}) {
      assertInvalidToken(type, claims(type).claims(values -> values.remove(claim)).build());
    }
  }

  private JwtClaimsSet.Builder claims(String type) {
    return JwtClaimsSet.builder()
        .issuer("deokhugam")
        .subject(UUID.randomUUID().toString())
        .issuedAt(Instant.now().minusSeconds(120))
        .expiresAt(Instant.now().plusSeconds(60))
        .id(UUID.randomUUID().toString())
        .claim("email", "reader@deokhugam.local")
        .claim("role", "USER")
        .claim("type", type)
        .claim("fid", UUID.randomUUID().toString());
  }

  private void assertInvalidToken(String type, JwtClaimsSet claims) {
    String token =
        new NimbusJwtEncoder(new ImmutableSecret<>(SECRET.getBytes(StandardCharsets.UTF_8)))
            .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
            .getTokenValue();
    NimbusJwtTokenProvider provider = provider(Duration.ofMinutes(15), Duration.ofDays(7));
    assertThatThrownBy(
            () -> {
              if ("access".equals(type)) {
                provider.parseAccessToken(token);
              } else {
                provider.parseRefreshToken(token);
              }
            })
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(AuthErrorCode.INVALID_TOKEN);
  }
}
