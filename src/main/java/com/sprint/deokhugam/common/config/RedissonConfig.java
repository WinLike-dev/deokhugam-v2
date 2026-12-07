package com.sprint.deokhugam.common.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// 분산 락 전용 클라이언트. Testcontainers의 @ServiceConnection 주소를 쓰도록 ConnectionDetails를 먼저 본다
@Configuration(proxyBeanMethods = false)
public class RedissonConfig {

  @Bean(destroyMethod = "shutdown")
  public RedissonClient redissonClient(
      ObjectProvider<DataRedisConnectionDetails> connectionDetails,
      ObjectProvider<DataRedisProperties> properties) {
    Config config = new Config();
    SingleServerConfig server = config.useSingleServer();

    DataRedisConnectionDetails details = connectionDetails.getIfAvailable();
    if (details != null && details.getStandalone() != null) {
      DataRedisConnectionDetails.Standalone standalone = details.getStandalone();
      String scheme = details.getSslBundle() != null ? "rediss://" : "redis://";
      server
          .setAddress(scheme + standalone.getHost() + ":" + standalone.getPort())
          .setDatabase(standalone.getDatabase())
          .setUsername(details.getUsername())
          .setPassword(details.getPassword());
    } else {
      DataRedisProperties redis = properties.getIfAvailable(DataRedisProperties::new);
      String scheme = redis.getSsl().isEnabled() ? "rediss://" : "redis://";
      server
          .setAddress(scheme + redis.getHost() + ":" + redis.getPort())
          .setDatabase(redis.getDatabase())
          .setUsername(redis.getUsername())
          .setPassword(redis.getPassword());
    }
    return Redisson.create(config);
  }
}
