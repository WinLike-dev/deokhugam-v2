package com.sprint.deokhugam.support;

import com.sprint.deokhugam.common.cache.CacheProperties;
import com.sprint.deokhugam.common.cache.RedisLookAsideCache;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

public final class CacheTestSupport {

  private CacheTestSupport() {}

  public static RedisLookAsideCache disabledCache() {
    Duration ttl = Duration.ofMinutes(1);
    CacheProperties properties =
        new CacheProperties(
            false,
            false,
            ttl,
            ttl,
            ttl,
            ttl,
            0.2,
            Duration.ofSeconds(5),
            Duration.ofSeconds(3),
            Duration.ofMillis(25));
    return new RedisLookAsideCache(
        new StringRedisTemplate(), new JsonMapper(), properties, new SimpleMeterRegistry());
  }
}
