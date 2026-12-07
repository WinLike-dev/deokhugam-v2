package com.sprint.deokhugam.auth.adapter.redis;

import com.sprint.deokhugam.auth.application.required.OAuth2CodeStorePort;
import com.sprint.deokhugam.user.domain.SocialProvider;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RedisOAuth2CodeStoreAdapter implements OAuth2CodeStorePort {

  private static final String KEY_PREFIX = "auth:oauth2:code:";
  private static final Pattern CODE_PATTERN = Pattern.compile("[A-Za-z0-9_-]{43}");
  private static final SecureRandom RANDOM = new SecureRandom();

  private final StringRedisTemplate redisTemplate;

  @Override
  public String issueCode(UUID userId, SocialProvider provider, Duration ttl) {
    String value = userId + ":" + provider.name();
    byte[] randomBytes = new byte[32];
    while (true) {
      RANDOM.nextBytes(randomBytes);
      String code = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
      Boolean stored = redisTemplate.opsForValue().setIfAbsent(KEY_PREFIX + code, value, ttl);
      if (Boolean.TRUE.equals(stored)) {
        return code;
      }
      if (stored == null) {
        throw new IllegalStateException("소셜 로그인 코드를 저장할 수 없습니다.");
      }
    }
  }

  @Override
  public Optional<OAuth2Code> consumeCode(String code) {
    if (code == null || !CODE_PATTERN.matcher(code).matches()) {
      return Optional.empty();
    }
    String value = redisTemplate.opsForValue().getAndDelete(KEY_PREFIX + code);
    if (value == null) {
      return Optional.empty();
    }
    String[] parts = value.split(":", 2);
    return Optional.of(new OAuth2Code(UUID.fromString(parts[0]), SocialProvider.valueOf(parts[1])));
  }
}
