package com.sprint.deokhugam.common.cache;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Component
@EnableConfigurationProperties(CacheProperties.class)
public class RedisLookAsideCache {

  private static final String LOCK_PREFIX = "lock:";
  private static final int SCAN_BATCH_SIZE = 128;
  private static final RedisScript<Long> RELEASE =
      RedisScript.of(
          """
          if redis.call('GET', KEYS[1]) == ARGV[1] then
            return redis.call('DEL', KEYS[1])
          end
          return 0
          """,
          Long.class);
  private static final RedisScript<Long> STORE_IF_OWNER =
      RedisScript.of(
          """
          if redis.call('GET', KEYS[1]) == ARGV[1] then
            redis.call('PSETEX', KEYS[2], ARGV[2], ARGV[3])
            return 1
          end
          return 0
          """,
          Long.class);

  private final StringRedisTemplate redis;
  private final ObjectMapper mapper;
  private final CacheProperties properties;
  private final Map<String, CompletableFuture<Object>> flights = new ConcurrentHashMap<>();
  private final Map<CacheRegion, Map<Result, Counter>> requests = new EnumMap<>(CacheRegion.class);
  private final Map<CacheRegion, Timer> loads = new EnumMap<>(CacheRegion.class);

  public RedisLookAsideCache(
      StringRedisTemplate redis,
      ObjectMapper mapper,
      CacheProperties properties,
      MeterRegistry registry) {
    this.redis = redis;
    this.mapper = mapper;
    this.properties = properties;
    for (CacheRegion region : CacheRegion.values()) {
      Map<Result, Counter> counters = new EnumMap<>(Result.class);
      for (Result result : Result.values()) {
        counters.put(
            result,
            registry.counter(
                "deokhugam.cache.requests",
                "cache",
                region.tag(),
                "result",
                result.name().toLowerCase(Locale.ROOT)));
      }
      requests.put(region, counters);
      loads.put(region, registry.timer("deokhugam.cache.load", "cache", region.tag()));
    }
  }

  public <T> T get(
      CacheRegion region,
      String suffix,
      boolean cacheable,
      TypeReference<T> type,
      Supplier<T> loader) {
    if (!enabled() || !cacheable || TransactionSynchronizationManager.isActualTransactionActive()) {
      record(region, Result.BYPASS);
      return load(region, loader);
    }

    String key = region.key(suffix);
    try {
      T cached = read(key, type);
      if (cached != null) {
        record(region, Result.HIT);
        return cached;
      }
    } catch (DataAccessException | JacksonException e) {
      error(region, "GET", e);
      return load(region, loader);
    }

    record(region, Result.MISS);
    if (properties.stampedeProtection()) {
      return singleFlight(region, key, type, loader);
    }

    T value = load(region, loader);
    if (value != null) {
      try {
        redis.opsForValue().set(key, mapper.writeValueAsString(value), properties.ttl(region));
      } catch (DataAccessException | JacksonException e) {
        error(region, "SET", e);
      }
    }
    return value;
  }

  public boolean enabled() {
    return properties.enabled();
  }

  public void evict(CacheRegion region, String suffix) {
    if (!enabled()) {
      return;
    }
    String key = region.key(suffix);
    try {
      redis.delete(List.of(LOCK_PREFIX + key, key));
      record(region, Result.EVICT);
    } catch (DataAccessException e) {
      error(region, "DEL", e);
    } finally {
      flights.remove(key);
    }
  }

  public void evictMatching(CacheRegion region, String suffixPrefix) {
    if (!enabled()) {
      return;
    }
    String prefix = region.key(suffixPrefix);
    try {
      // 락을 먼저 지워 커밋 전 조회 결과가 뒤늦게 저장되는 것을 막는다.
      deleteMatching(LOCK_PREFIX + prefix);
      deleteMatching(prefix);
      record(region, Result.EVICT);
    } catch (DataAccessException e) {
      error(region, "SCAN/DEL", e);
    } finally {
      flights.keySet().removeIf(key -> key.startsWith(prefix));
    }
  }

  @SuppressWarnings("unchecked")
  private <T> T singleFlight(
      CacheRegion region, String key, TypeReference<T> type, Supplier<T> loader) {
    CompletableFuture<Object> current = new CompletableFuture<>();
    CompletableFuture<Object> existing = flights.putIfAbsent(key, current);
    if (existing != null) {
      record(region, Result.STAMPEDE_WAIT);
      try {
        return (T) existing.get(properties.lockWait().toNanos(), TimeUnit.NANOSECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (ExecutionException e) {
        if (e.getCause() instanceof RuntimeException cause) {
          throw cause;
        }
        throw (Error) e.getCause();
      } catch (TimeoutException ignored) {
      }
      return load(region, loader);
    }

    try {
      T value = loadWithLock(region, key, type, loader);
      current.complete(value);
      return value;
    } catch (RuntimeException | Error e) {
      current.completeExceptionally(e);
      throw e;
    } finally {
      flights.remove(key, current);
    }
  }

  private <T> T loadWithLock(
      CacheRegion region, String key, TypeReference<T> type, Supplier<T> loader) {
    String lockKey = LOCK_PREFIX + key;
    String token = UUID.randomUUID().toString();
    boolean acquired;
    try {
      acquired =
          Boolean.TRUE.equals(
              redis.opsForValue().setIfAbsent(lockKey, token, properties.lockLease()));
    } catch (DataAccessException e) {
      error(region, "LOCK", e);
      return load(region, loader);
    }

    if (!acquired) {
      record(region, Result.STAMPEDE_WAIT);
      T cached = waitForCache(region, key, type);
      return cached != null ? cached : load(region, loader);
    }

    try {
      try {
        T cached = read(key, type);
        if (cached != null) {
          record(region, Result.HIT);
          return cached;
        }
      } catch (DataAccessException | JacksonException e) {
        error(region, "GET", e);
        return load(region, loader);
      }

      T value = load(region, loader);
      if (value != null) {
        try {
          redis.execute(
              STORE_IF_OWNER,
              List.of(lockKey, key),
              token,
              Long.toString(ttlWithJitter(region)),
              mapper.writeValueAsString(value));
        } catch (DataAccessException | JacksonException e) {
          error(region, "SET", e);
        }
      }
      return value;
    } finally {
      try {
        redis.execute(RELEASE, List.of(lockKey), token);
      } catch (DataAccessException e) {
        error(region, "UNLOCK", e);
      }
    }
  }

  private <T> T waitForCache(CacheRegion region, String key, TypeReference<T> type) {
    long started = System.nanoTime();
    long wait = properties.lockWait().toNanos();
    long interval = properties.lockPollInterval().toNanos();
    try {
      for (long remaining = wait; remaining > 0; remaining = wait - (System.nanoTime() - started)) {
        TimeUnit.NANOSECONDS.sleep(Math.min(remaining, interval));
        T cached = read(key, type);
        if (cached != null) {
          record(region, Result.HIT);
          return cached;
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (DataAccessException | JacksonException e) {
      error(region, "GET", e);
    }
    return null;
  }

  private <T> T read(String key, TypeReference<T> type) {
    String json = redis.opsForValue().get(key);
    return json == null ? null : mapper.readValue(json, type);
  }

  private <T> T load(CacheRegion region, Supplier<T> supplier) {
    return loads.get(region).record(supplier);
  }

  private long ttlWithJitter(CacheRegion region) {
    long baseMillis = properties.ttl(region).toMillis();
    double jitter = properties.jitterRatio();
    return Math.max(
        1,
        Math.round(baseMillis * (1 + (ThreadLocalRandom.current().nextDouble() * 2 - 1) * jitter)));
  }

  private void deleteMatching(String prefix) {
    ScanOptions options =
        ScanOptions.scanOptions().match(prefix + "*").count(SCAN_BATCH_SIZE).build();
    try (var keys = redis.scan(options)) {
      List<String> batch = new ArrayList<>(SCAN_BATCH_SIZE);
      while (keys.hasNext()) {
        batch.add(keys.next());
        if (batch.size() == SCAN_BATCH_SIZE) {
          redis.unlink(batch);
          batch.clear();
        }
      }
      if (!batch.isEmpty()) {
        redis.unlink(batch);
      }
    }
  }

  private void record(CacheRegion region, Result result) {
    requests.get(region).get(result).increment();
  }

  private void error(CacheRegion region, String operation, Exception e) {
    record(region, Result.ERROR);
    log.warn("캐시 처리 실패. cache={}, operation={}, cause={}", region.tag(), operation, e.toString());
  }

  private enum Result {
    HIT,
    MISS,
    EVICT,
    STAMPEDE_WAIT,
    BYPASS,
    ERROR
  }
}
