package com.sprint.deokhugam.user.domain;

import java.util.Arrays;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum SocialProvider {
  GOOGLE("google"),
  KAKAO("kakao");

  private final String registrationId;

  public static Optional<SocialProvider> fromRegistrationId(String registrationId) {
    return Arrays.stream(values())
        .filter(provider -> provider.registrationId.equals(registrationId))
        .findFirst();
  }
}
