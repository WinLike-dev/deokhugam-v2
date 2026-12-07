package com.sprint.deokhugam.auth.application.required;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

public interface TokenStorePort {

  enum RotateResult {
    ROTATED,
    REUSE_DETECTED,
    INVALID
  }

  void saveRefreshToken(UUID userId, String familyId, String jti, Duration ttl);

  RotateResult rotateRefreshToken(
      UUID userId,
      String familyId,
      String oldJti,
      String newJti,
      Duration newTtl,
      Duration oldRemainingTtl);

  void revokeFamily(UUID userId, String familyId);

  void revokeAllUserSessions(UUID userId, Duration accessTokenTtl);

  void blacklistAccessToken(String jti, Duration remainingTtl);

  boolean isAccessTokenRevoked(UUID userId, String jti, Instant issuedAt);
}
