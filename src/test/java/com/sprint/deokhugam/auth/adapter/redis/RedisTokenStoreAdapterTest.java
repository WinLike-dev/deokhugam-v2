package com.sprint.deokhugam.auth.adapter.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sprint.deokhugam.auth.application.required.TokenStorePort.RotateResult;
import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.support.RedisTestcontainersConfig;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.test.autoconfigure.DataRedisTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

@DataRedisTest
@Import({RedisTestcontainersConfig.class, RedisTokenStoreAdapter.class})
class RedisTokenStoreAdapterTest {
  private static final Duration TTL = Duration.ofMinutes(15);

  @Autowired RedisTokenStoreAdapter store;
  @Autowired StringRedisTemplate redis;

  @ParameterizedTest
  @ValueSource(longs = {0, 1, 999})
  @DisplayName("JWT 발급과 탈퇴가 같은 초이면 밀리초 경계에서도 차단한다")
  void revokeWithinSameSecond(long millis) {
    UUID userId = UUID.randomUUID();
    Instant issuedAt = Instant.parse("2026-01-01T00:00:00Z");
    redis
        .opsForValue()
        .set("auth:revoked-before:" + userId, Long.toString(issuedAt.toEpochMilli() + millis), TTL);

    assertThat(store.isAccessTokenRevoked(userId, UUID.randomUUID().toString(), issuedAt)).isTrue();
  }

  @Test
  @DisplayName("탈퇴 완료 후 진행 중이던 로그인이 세션을 저장할 수 없다")
  void cannotSaveSessionAfterWithdrawal() {
    UUID userId = UUID.randomUUID();
    store.revokeAllUserSessions(userId, TTL);

    assertThatThrownBy(
            () -> store.saveRefreshToken(userId, UUID.randomUUID().toString(), "new", TTL))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(AuthErrorCode.INVALID_TOKEN);
  }

  @Test
  @DisplayName("탈퇴하면 모든 기기의 Refresh 패밀리가 제거된다")
  void revokeAllFamilies() {
    UUID userId = UUID.randomUUID();
    String a = UUID.randomUUID().toString();
    String b = UUID.randomUUID().toString();
    store.saveRefreshToken(userId, a, "a", TTL);
    store.saveRefreshToken(userId, b, "b", TTL);

    store.revokeAllUserSessions(userId, TTL);

    assertThat(redis.hasKey("auth:rt:family:" + a)).isFalse();
    assertThat(redis.hasKey("auth:rt:family:" + b)).isFalse();
    assertThat(store.rotateRefreshToken(userId, b, "b", "next", TTL, TTL))
        .isEqualTo(RotateResult.INVALID);
  }

  @Test
  @DisplayName("동일 Refresh 동시 사용은 한 번만 회전하고 패밀리를 폐기한다")
  void concurrentRotationRevokesFamily() throws Exception {
    UUID userId = UUID.randomUUID();
    String family = UUID.randomUUID().toString();
    String old = UUID.randomUUID().toString();
    store.saveRefreshToken(userId, family, old, TTL);
    CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first =
          executor.submit(
              () -> {
                start.await();
                return store.rotateRefreshToken(userId, family, old, "first", TTL, TTL);
              });
      var second =
          executor.submit(
              () -> {
                start.await();
                return store.rotateRefreshToken(userId, family, old, "second", TTL, TTL);
              });
      start.countDown();
      assertThat(java.util.List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(RotateResult.ROTATED, RotateResult.REUSE_DETECTED);
    }
    assertThat(redis.hasKey("auth:rt:family:" + family)).isFalse();
  }
}
