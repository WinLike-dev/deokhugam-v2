package com.sprint.deokhugam.common.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sprint.deokhugam.support.RedisTestcontainersConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.test.autoconfigure.DataRedisTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@DataRedisTest
@Import(RedisTestcontainersConfig.class)
class RedisLookAsideCacheTest {

  private static final CacheRegion REGION = CacheRegion.BOOK_DETAIL;
  private static final TypeReference<List<String>> TYPE = new TypeReference<>() {};
  private static final Duration TTL = Duration.ofSeconds(30);
  private static final List<String> LOADED = List.of("도서");

  @Autowired StringRedisTemplate redis;
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final AtomicInteger calls = new AtomicInteger();
  private final String prefix = UUID.randomUUID() + ":";

  @AfterEach
  void clearKeys() {
    cache(true).evictMatching(REGION, prefix);
    registry.close();
  }

  @Test
  void 미스_후_저장된_값을_조회한다() {
    RedisLookAsideCache cache = cache(true);
    assertThat(read(cache, "hit", this::load)).isEqualTo(LOADED);
    assertThat(read(cache, "hit", this::load)).isEqualTo(LOADED);

    assertThat(calls.get()).isOne();
    assertThat(counter("miss")).isEqualTo(1);
    assertThat(counter("hit")).isEqualTo(1);
    assertThat(registry.get("deokhugam.cache.load").tag("cache", REGION.tag()).timer().count())
        .isEqualTo(1);
  }

  @Test
  void ttl에_기본값의_20퍼센트_이내_지터를_적용한다() {
    RedisLookAsideCache cache = cache(true);
    List<Long> observed = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      String suffix = "ttl:" + i;
      long start = System.nanoTime();
      read(cache, suffix, this::load);
      long remaining = redis.getExpire(REGION.key(prefix + suffix), TimeUnit.MILLISECONDS);
      long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

      assertThat(remaining).isPositive().isLessThanOrEqualTo(36_000L);
      assertThat(remaining + elapsed + 1).isGreaterThanOrEqualTo(24_000L);
      observed.add(remaining);
    }
    assertThat(observed.stream().distinct().count()).isGreaterThan(1);
  }

  @Test
  void 동시_요청_50건을_한_번의_DB_조회로_합친다() throws Exception {
    RedisLookAsideCache cache = cache(true);
    CountDownLatch ready = new CountDownLatch(50);
    CountDownLatch start = new CountDownLatch(1);
    CountDownLatch loaded = new CountDownLatch(1);

    try (var executor = Executors.newFixedThreadPool(50)) {
      List<Future<List<String>>> responses = new ArrayList<>();
      for (int i = 0; i < 50; i++) {
        responses.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  start.await();
                  return read(
                      cache,
                      "concurrent",
                      () -> {
                        awaitLatch(loaded);
                        return load();
                      });
                }));
      }
      try {
        assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        await().atMost(Duration.ofSeconds(2)).until(() -> counter("stampede_wait") == 49);
      } finally {
        start.countDown();
        loaded.countDown();
      }
      for (Future<List<String>> response : responses) {
        assertThat(response.get(5, TimeUnit.SECONDS)).isEqualTo(LOADED);
      }
    }
    assertThat(calls.get()).isOne();
    assertThat(counter("miss")).isEqualTo(50);
  }

  @Test
  void 다른_캐시_인스턴스는_락을_보유한_인스턴스의_결과를_읽는다() throws Exception {
    RedisLookAsideCache first = cache(true);
    RedisLookAsideCache second = cache(true);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);

    try (var executor = Executors.newFixedThreadPool(2)) {
      Future<List<String>> owner =
          executor.submit(
              () ->
                  read(
                      first,
                      "lock",
                      () -> {
                        entered.countDown();
                        awaitLatch(release);
                        return load();
                      }));
      try {
        assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(redis.hasKey("lock:" + REGION.key(prefix + "lock"))).isTrue();

        Future<List<String>> waiter = executor.submit(() -> read(second, "lock", this::load));
        await().atMost(Duration.ofSeconds(2)).until(() -> counter("stampede_wait") == 1);
        release.countDown();
        assertThat(waiter.get(5, TimeUnit.SECONDS)).isEqualTo(LOADED);
        assertThat(owner.get(5, TimeUnit.SECONDS)).isEqualTo(LOADED);
      } finally {
        release.countDown();
      }
    }
    assertThat(calls.get()).isOne();
    assertThat(redis.hasKey("lock:" + REGION.key(prefix + "lock"))).isFalse();
  }

  @Test
  void 단순_TTL은_동시_미스마다_조회하고_기본_TTL로_저장한다() throws Exception {
    RedisLookAsideCache cache = cache(false);
    CountDownLatch entered = new CountDownLatch(2);
    CountDownLatch release = new CountDownLatch(1);
    Supplier<List<String>> loader =
        () -> {
          entered.countDown();
          awaitLatch(release);
          return load();
        };

    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> read(cache, "simple", loader));
      var second = executor.submit(() -> read(cache, "simple", loader));
      try {
        assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(redis.hasKey("lock:" + REGION.key(prefix + "simple"))).isFalse();
      } finally {
        release.countDown();
      }
      assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(LOADED);
      assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(LOADED);
    }
    assertThat(redis.getExpire(REGION.key(prefix + "simple"), TimeUnit.MILLISECONDS))
        .isBetween(29_000L, 30_000L);
    assertThat(calls.get()).isEqualTo(2);
    assertThat(counter("stampede_wait")).isZero();
  }

  @Test
  void Redis에_연결할_수_없으면_DB_결과를_반환한다() throws Exception {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }
    LettuceConnectionFactory unavailable =
        new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", closedPort));
    unavailable.afterPropertiesSet();
    try {
      RedisLookAsideCache cache = cache(new StringRedisTemplate(unavailable), true);
      assertThat(read(cache, "outage", this::load)).isEqualTo(LOADED);
      assertThat(calls.get()).isOne();
      assertThat(counter("error")).isEqualTo(1);
    } finally {
      unavailable.destroy();
    }
  }

  @Test
  void 패턴에_해당하는_값만_여러_SCAN_배치에서_제거한다() {
    RedisLookAsideCache cache = cache(false);
    List<String> targetKeys = new ArrayList<>();
    for (int i = 0; i < 280; i++) {
      targetKeys.add(REGION.key(prefix + "delete:" + i));
    }
    targetKeys.forEach(key -> redis.opsForValue().set(key, "value", TTL));
    read(cache, "keep", this::load);

    cache.evictMatching(REGION, prefix + "delete:");

    assertThat(redis.countExistingKeys(targetKeys)).isZero();
    assertThat(redis.hasKey(REGION.key(prefix + "keep"))).isTrue();
    assertThat(counter("evict")).isEqualTo(1);
  }

  @Test
  void 조회_중_무효화된_락은_이전_응답을_저장할_수_없다() throws Exception {
    RedisLookAsideCache cache = cache(true);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    List<String> updated = List.of("수정된 도서");

    try (var executor = Executors.newSingleThreadExecutor()) {
      var old =
          executor.submit(
              () ->
                  read(
                      cache,
                      "stale",
                      () -> {
                        entered.countDown();
                        awaitLatch(release);
                        return LOADED;
                      }));
      try {
        assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
        cache.evict(REGION, prefix + "stale");
        assertThat(read(cache, "stale", () -> updated)).isEqualTo(updated);
      } finally {
        release.countDown();
      }
      assertThat(old.get(5, TimeUnit.SECONDS)).isEqualTo(LOADED);
    }
    assertThat(read(cache, "stale", this::load)).isEqualTo(updated);
    assertThat(calls.get()).isZero();
  }

  private List<String> read(
      RedisLookAsideCache cache, String suffix, Supplier<List<String>> loader) {
    return cache.get(REGION, prefix + suffix, true, TYPE, loader);
  }

  private List<String> load() {
    calls.incrementAndGet();
    return LOADED;
  }

  private double counter(String result) {
    return registry
        .get("deokhugam.cache.requests")
        .tags("cache", REGION.tag(), "result", result)
        .counter()
        .count();
  }

  private RedisLookAsideCache cache(boolean protectedMode) {
    return cache(redis, protectedMode);
  }

  private RedisLookAsideCache cache(StringRedisTemplate redisTemplate, boolean protectedMode) {
    CacheProperties properties =
        new CacheProperties(
            true,
            protectedMode,
            TTL,
            TTL,
            TTL,
            TTL,
            0.2,
            Duration.ofSeconds(5),
            Duration.ofSeconds(3),
            Duration.ofMillis(25));
    return new RedisLookAsideCache(redisTemplate, new JsonMapper(), properties, registry);
  }

  private static void awaitLatch(CountDownLatch latch) {
    try {
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }
}
