package com.sprint.deokhugam.auth.application.required;

import com.sprint.deokhugam.user.domain.SocialProvider;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

public interface OAuth2CodeStorePort {

  String issueCode(UUID userId, SocialProvider provider, Duration ttl);

  Optional<OAuth2Code> consumeCode(String code);

  record OAuth2Code(UUID userId, SocialProvider provider) {}
}
