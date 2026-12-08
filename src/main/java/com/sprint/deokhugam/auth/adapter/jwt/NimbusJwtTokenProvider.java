package com.sprint.deokhugam.auth.adapter.jwt;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.sprint.deokhugam.auth.application.required.TokenProviderPort;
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
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.MappedJwtClaimSetConverter;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

// Nimbus HS256으로 Access·Refresh JWT를 발급하고 검증한다
@Component
public class NimbusJwtTokenProvider implements TokenProviderPort {

  private static final String CLAIM_EMAIL = "email";
  private static final String CLAIM_ROLE = "role";
  private static final String CLAIM_TYPE = "type";
  private static final String CLAIM_FAMILY = "fid";
  private static final String TYPE_ACCESS = "access";
  private static final String TYPE_REFRESH = "refresh";
  static final String DEV_EXAMPLE_SECRET =
      "deokhugam-local-dev-jwt-secret-key-change-me-in-prod-32bytes";

  private final JwtProperties properties;
  private final JwtEncoder jwtEncoder;
  private final JwtDecoder jwtDecoder;

  @Autowired
  public NimbusJwtTokenProvider(JwtProperties properties, Environment environment) {
    this(properties);
    rejectDevelopmentSecretOutsideLocal(properties, environment);
  }

  public NimbusJwtTokenProvider(JwtProperties properties) {
    byte[] keyBytes = properties.secret().getBytes(StandardCharsets.UTF_8);
    if (keyBytes.length < 32) {
      throw new IllegalArgumentException("JWT 시크릿은 최소 32바이트 이상이어야 합니다.");
    }
    SecretKey secretKey = new SecretKeySpec(keyBytes, "HmacSHA256");
    this.properties = properties;
    this.jwtEncoder = new NimbusJwtEncoder(new ImmutableSecret<>(secretKey));
    NimbusJwtDecoder decoder =
        NimbusJwtDecoder.withSecretKey(secretKey).macAlgorithm(MacAlgorithm.HS256).build();
    MappedJwtClaimSetConverter converter = MappedJwtClaimSetConverter.withDefaults(Map.of());
    decoder.setClaimSetConverter(
        claims -> {
          // Nimbus가 누락된 iat를 exp에서 추정하지 않도록 원본 클레임을 확인한다
          if (claims.get("iat") == null) {
            throw new IllegalArgumentException("토큰 발급 시각이 없습니다.");
          }
          return converter.convert(claims);
        });
    decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.issuer()));
    this.jwtDecoder = decoder;
  }

  // 개발 예시 키는 prod이거나 dev/test가 아닌 환경에서 기동 자체를 막는다
  private static void rejectDevelopmentSecretOutsideLocal(
      JwtProperties properties, Environment environment) {
    boolean local =
        environment.acceptsProfiles(Profiles.of("dev"))
            || environment.acceptsProfiles(Profiles.of("test"));
    boolean production = environment.acceptsProfiles(Profiles.of("prod"));
    if ((production || !local) && DEV_EXAMPLE_SECRET.equals(properties.secret())) {
      throw new IllegalStateException("개발용 JWT 시크릿을 운영 환경에서 사용할 수 없습니다.");
    }
  }

  @Override
  public TokenPair issueTokenPair(AuthPrincipal principal, String familyId) {
    Instant now = Instant.now();
    String accessJti = UUID.randomUUID().toString();
    String refreshJti = UUID.randomUUID().toString();
    String accessToken =
        encodeToken(principal, TYPE_ACCESS, accessJti, null, now, properties.accessExpiration());
    String refreshToken =
        encodeToken(
            principal, TYPE_REFRESH, refreshJti, familyId, now, properties.refreshExpiration());
    return new TokenPair(
        accessToken,
        refreshToken,
        refreshJti,
        familyId,
        properties.accessExpiration().toSeconds(),
        properties.refreshExpiration().toSeconds());
  }

  @Override
  public ParsedAccessToken parseAccessToken(String token) {
    Jwt jwt = decodeWithType(token, TYPE_ACCESS);
    AuthPrincipal principal = extractPrincipal(jwt);
    return new ParsedAccessToken(principal, jwt.getId(), jwt.getIssuedAt(), jwt.getExpiresAt());
  }

  @Override
  public ParsedRefreshToken parseRefreshToken(String token) {
    Jwt jwt = decodeWithType(token, TYPE_REFRESH);
    AuthPrincipal principal = extractPrincipal(jwt);
    String familyId = jwt.getClaimAsString(CLAIM_FAMILY);
    if (familyId == null || familyId.isBlank() || jwt.getId() == null) {
      throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "Refresh 토큰 클레임이 누락되었습니다.");
    }
    return new ParsedRefreshToken(principal, jwt.getId(), familyId, jwt.getExpiresAt());
  }

  private Jwt decodeWithType(String token, String expectedType) {
    try {
      Jwt jwt = jwtDecoder.decode(token);
      if (!expectedType.equals(jwt.getClaimAsString(CLAIM_TYPE))) {
        throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "토큰 유형이 일치하지 않습니다.");
      }
      if (jwt.getId() == null
          || jwt.getId().isBlank()
          || jwt.getIssuedAt() == null
          || jwt.getExpiresAt() == null) {
        throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "토큰 클레임이 누락되었습니다.");
      }
      // Redis 폐기 키의 TTL과 맞추기 위해 만료 유예를 허용하지 않는다
      if (!jwt.getExpiresAt().isAfter(Instant.now())) {
        throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "만료된 토큰입니다.");
      }
      return jwt;
    } catch (BusinessException e) {
      throw e;
    } catch (JwtException | IllegalArgumentException e) {
      throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "토큰 파싱 실패", e);
    }
  }

  private AuthPrincipal extractPrincipal(Jwt jwt) {
    try {
      UUID userId = UUID.fromString(jwt.getSubject());
      String email = jwt.getClaimAsString(CLAIM_EMAIL);
      Role role = Role.valueOf(jwt.getClaimAsString(CLAIM_ROLE));
      return new AuthPrincipal(userId, email, role);
    } catch (IllegalArgumentException | NullPointerException e) {
      throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "토큰 주체 파싱 실패", e);
    }
  }

  private String encodeToken(
      AuthPrincipal principal,
      String type,
      String jti,
      String familyId,
      Instant now,
      Duration expiration) {
    JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
    JwtClaimsSet.Builder claims =
        JwtClaimsSet.builder()
            .issuer(properties.issuer())
            .issuedAt(now)
            .expiresAt(now.plus(expiration))
            .id(jti)
            .subject(principal.userId().toString())
            .claim(CLAIM_EMAIL, principal.email())
            .claim(CLAIM_ROLE, principal.role().name())
            .claim(CLAIM_TYPE, type);
    if (familyId != null) {
      claims.claim(CLAIM_FAMILY, familyId);
    }
    return jwtEncoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
  }
}
