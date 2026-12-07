package com.sprint.deokhugam.auth.adapter.jwt;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.sprint.deokhugam.auth.application.required.TokenProviderPort;
import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.auth.domain.AuthPrincipal;
import com.sprint.deokhugam.auth.domain.TokenPair;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.user.domain.Role;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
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

  private final JwtProperties properties;
  private final JwtEncoder jwtEncoder;
  private final JwtDecoder jwtDecoder;

  public NimbusJwtTokenProvider(JwtProperties properties) {
    byte[] keyBytes = properties.secret().getBytes(StandardCharsets.UTF_8);
    if (keyBytes.length < 32) {
      throw new IllegalArgumentException("JWT 시크릿은 최소 32바이트 이상이어야 합니다.");
    }
    SecretKey secretKey = new SecretKeySpec(keyBytes, "HmacSHA256");
    this.properties = properties;
    this.jwtEncoder = new NimbusJwtEncoder(new ImmutableSecret<>(secretKey));
    this.jwtDecoder =
        NimbusJwtDecoder.withSecretKey(secretKey).macAlgorithm(MacAlgorithm.HS256).build();
  }

  @Override
  public TokenPair issueTokenPair(AuthPrincipal principal, String familyId) {
    Instant now = Instant.now();
    String accessToken =
        encodeToken(principal, TYPE_ACCESS, null, now, properties.accessExpiration());
    String refreshToken =
        encodeToken(principal, TYPE_REFRESH, familyId, now, properties.refreshExpiration());
    return new TokenPair(
        accessToken,
        refreshToken,
        properties.accessExpiration().toSeconds(),
        properties.refreshExpiration().toSeconds());
  }

  @Override
  public AuthPrincipal parseAccessToken(String token) {
    try {
      Jwt jwt = jwtDecoder.decode(token);
      if (!TYPE_ACCESS.equals(jwt.getClaimAsString(CLAIM_TYPE))) {
        throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "Access 토큰이 아닙니다.");
      }
      UUID userId = UUID.fromString(jwt.getSubject());
      String email = jwt.getClaimAsString(CLAIM_EMAIL);
      Role role = Role.valueOf(jwt.getClaimAsString(CLAIM_ROLE));
      return new AuthPrincipal(userId, email, role);
    } catch (BusinessException e) {
      throw e;
    } catch (JwtException | IllegalArgumentException e) {
      throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "토큰 파싱 실패", e);
    }
  }

  private String encodeToken(
      AuthPrincipal principal,
      String type,
      String familyId,
      Instant now,
      java.time.Duration expiration) {
    JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
    JwtClaimsSet.Builder claims =
        JwtClaimsSet.builder()
            .issuer(properties.issuer())
            .issuedAt(now)
            .expiresAt(now.plus(expiration))
            .id(UUID.randomUUID().toString())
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
