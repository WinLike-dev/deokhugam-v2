package com.sprint.deokhugam.auth.adapter.redis;

import com.sprint.deokhugam.auth.application.required.TokenStorePort;
import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.common.exception.BusinessException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

// Redis에 Refresh Token 패밀리(RTR·재사용 탐지)와 Access Token 블랙리스트를 저장한다
@Component
@RequiredArgsConstructor
public class RedisTokenStoreAdapter implements TokenStorePort {

  private static final String KEY_FAMILY_PREFIX = "auth:rt:family:";
  private static final String KEY_USED_PREFIX = "auth:rt:used:";
  private static final String KEY_USER_FAMILIES_PREFIX = "auth:rt:user:";
  private static final String KEY_BLACKLIST_PREFIX = "auth:bl:";
  private static final String KEY_REVOKED_BEFORE_PREFIX = "auth:revoked-before:";

  // 탈퇴와 로그인 저장이 겹쳐도 폐기 이후 새 패밀리가 생기지 않도록 한다
  private static final DefaultRedisScript<Long> SAVE_SCRIPT =
      new DefaultRedisScript<>(
          """
          if redis.call('EXISTS', KEYS[3]) == 1 then
            return 0
          end
          redis.call('PSETEX', KEYS[1], ARGV[2], ARGV[1])
          redis.call('SADD', KEYS[2], ARGV[3])
          if redis.call('PTTL', KEYS[2]) < tonumber(ARGV[2]) then
            redis.call('PEXPIRE', KEYS[2], ARGV[2])
          end
          return 1
          """,
          Long.class);

  private static final DefaultRedisScript<Long> REVOKE_ALL_SCRIPT =
      new DefaultRedisScript<>(
          """
          local now = redis.call('TIME')
          local revokedAt = now[1] * 1000 + math.floor(now[2] / 1000)
          redis.call('PSETEX', KEYS[2], ARGV[1], tostring(revokedAt))
          local families = redis.call('SMEMBERS', KEYS[1])
          for _, familyId in ipairs(families) do
            redis.call('DEL', ARGV[2] .. familyId)
          end
          redis.call('DEL', KEYS[1])
          return 1
          """,
          Long.class);

  // 재사용 감지(-1), 불일치/만료(0), 정상 로테이션(1)을 단일 원자 연산으로 처리한다
  private static final DefaultRedisScript<Long> ROTATE_SCRIPT =
      new DefaultRedisScript<>(
          """
          local familyKey = KEYS[1]
          local usedKey = KEYS[2]
          local userFamiliesKey = KEYS[3]
          local oldJti = ARGV[1]
          local newJti = ARGV[2]
          local newTtlMs = tonumber(ARGV[3])
          local oldRemTtlMs = tonumber(ARGV[4])
          local familyId = ARGV[5]

          if redis.call('EXISTS', KEYS[4]) == 1 then
            return 0
          end

          if redis.call('EXISTS', usedKey) == 1 then
            redis.call('DEL', familyKey)
            redis.call('SREM', userFamiliesKey, familyId)
            return -1
          end

          local current = redis.call('GET', familyKey)
          if not current or current ~= oldJti then
            return 0
          end

          redis.call('PSETEX', familyKey, newTtlMs, newJti)
          redis.call('SADD', userFamiliesKey, familyId)
          if redis.call('PTTL', userFamiliesKey) < newTtlMs then
            redis.call('PEXPIRE', userFamiliesKey, newTtlMs)
          end
          if oldRemTtlMs > 0 then
            redis.call('PSETEX', usedKey, oldRemTtlMs, familyId)
          end
          return 1
          """,
          Long.class);

  private final StringRedisTemplate redisTemplate;

  @Override
  public void saveRefreshToken(UUID userId, String familyId, String jti, Duration ttl) {
    Long result =
        redisTemplate.execute(
            SAVE_SCRIPT,
            List.of(familyKey(familyId), userFamiliesKey(userId), revokedBeforeKey(userId)),
            jti,
            String.valueOf(ttl.toMillis()),
            familyId);
    if (!Long.valueOf(1L).equals(result)) {
      throw new BusinessException(AuthErrorCode.INVALID_TOKEN, "폐기된 사용자 세션입니다.");
    }
  }

  @Override
  public RotateResult rotateRefreshToken(
      UUID userId,
      String familyId,
      String oldJti,
      String newJti,
      Duration newTtl,
      Duration oldRemainingTtl) {
    long remMs = Math.max(0L, oldRemainingTtl.toMillis());
    Long result =
        redisTemplate.execute(
            ROTATE_SCRIPT,
            List.of(
                familyKey(familyId),
                usedKey(oldJti),
                userFamiliesKey(userId),
                revokedBeforeKey(userId)),
            oldJti,
            newJti,
            String.valueOf(newTtl.toMillis()),
            String.valueOf(remMs),
            familyId);

    if (Long.valueOf(1L).equals(result)) {
      return RotateResult.ROTATED;
    }
    if (Long.valueOf(-1L).equals(result)) {
      return RotateResult.REUSE_DETECTED;
    }
    return RotateResult.INVALID;
  }

  @Override
  public void revokeFamily(UUID userId, String familyId) {
    redisTemplate.delete(familyKey(familyId));
    if (userId != null) {
      redisTemplate.opsForSet().remove(userFamiliesKey(userId), familyId);
    }
  }

  @Override
  public void revokeAllUserSessions(UUID userId, Duration accessTokenTtl) {
    // 다른 기기에서 발급된 Access Token도 즉시 거부되도록 기준 시각을 남긴다
    redisTemplate.execute(
        REVOKE_ALL_SCRIPT,
        List.of(userFamiliesKey(userId), revokedBeforeKey(userId)),
        String.valueOf(accessTokenTtl.toMillis()),
        KEY_FAMILY_PREFIX);
  }

  @Override
  public void blacklistAccessToken(String jti, Duration remainingTtl) {
    if (jti == null || remainingTtl == null || remainingTtl.isZero() || remainingTtl.isNegative()) {
      return;
    }
    redisTemplate.opsForValue().set(blacklistKey(jti), "revoked", remainingTtl);
  }

  @Override
  public boolean isAccessTokenRevoked(UUID userId, String jti, Instant issuedAt) {
    List<String> values =
        redisTemplate.opsForValue().multiGet(List.of(blacklistKey(jti), revokedBeforeKey(userId)));
    if (values == null) {
      return false;
    }
    if (values.get(0) != null) {
      return true;
    }
    String revokedBefore = values.get(1);
    if (revokedBefore != null && issuedAt != null) {
      long revokedAtMillis = Long.parseLong(revokedBefore);
      return issuedAt.toEpochMilli() <= revokedAtMillis;
    }
    return false;
  }

  private String familyKey(String familyId) {
    return KEY_FAMILY_PREFIX + familyId;
  }

  private String usedKey(String jti) {
    return KEY_USED_PREFIX + jti;
  }

  private String userFamiliesKey(UUID userId) {
    return KEY_USER_FAMILIES_PREFIX + userId;
  }

  private String blacklistKey(String jti) {
    return KEY_BLACKLIST_PREFIX + jti;
  }

  private String revokedBeforeKey(UUID userId) {
    return KEY_REVOKED_BEFORE_PREFIX + userId;
  }
}
