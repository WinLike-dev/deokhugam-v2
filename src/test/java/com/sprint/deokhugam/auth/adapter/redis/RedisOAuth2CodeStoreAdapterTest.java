package com.sprint.deokhugam.auth.adapter.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sprint.deokhugam.auth.application.required.OAuth2CodeStorePort.OAuth2Code;
import com.sprint.deokhugam.support.RedisTestcontainersConfig;
import com.sprint.deokhugam.user.domain.SocialProvider;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.test.autoconfigure.DataRedisTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

@DataRedisTest
@Import({RedisTestcontainersConfig.class, RedisOAuth2CodeStoreAdapter.class})
class RedisOAuth2CodeStoreAdapterTest {

  private static final Duration TTL = Duration.ofSeconds(60);

  @Autowired private RedisOAuth2CodeStoreAdapter store;
  @Autowired private StringRedisTemplate redis;

  @Test
  void consumesOnce() {
    UUID userId = UUID.randomUUID();
    String code = store.issueCode(userId, SocialProvider.GOOGLE, TTL);

    assertThat(code).matches("[A-Za-z0-9_-]{43}");
    assertThat(redis.getExpire("auth:oauth2:code:" + code)).isBetween(55L, 60L);
    assertThat(store.consumeCode(code)).contains(new OAuth2Code(userId, SocialProvider.GOOGLE));
    assertThat(store.consumeCode(code)).isEmpty();
  }

  @Test
  void onlyOneConcurrentConsumerSucceeds() throws Exception {
    UUID userId = UUID.randomUUID();
    String code = store.issueCode(userId, SocialProvider.KAKAO, TTL);
    var ready = new CountDownLatch(2);
    var start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      Callable<Optional<OAuth2Code>> consume =
          () -> {
            ready.countDown();
            start.await();
            return store.consumeCode(code);
          };
      var first = executor.submit(consume);
      var second = executor.submit(consume);
      try {
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      } finally {
        start.countDown();
      }
      assertThat(List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(
              Optional.of(new OAuth2Code(userId, SocialProvider.KAKAO)), Optional.empty());
    }
  }

  @Test
  void expiresInRedis() {
    String code = store.issueCode(UUID.randomUUID(), SocialProvider.KAKAO, Duration.ofMillis(150));

    await().atMost(Duration.ofSeconds(5)).until(() -> !redis.hasKey("auth:oauth2:code:" + code));
    assertThat(store.consumeCode(code)).isEmpty();
  }
}
