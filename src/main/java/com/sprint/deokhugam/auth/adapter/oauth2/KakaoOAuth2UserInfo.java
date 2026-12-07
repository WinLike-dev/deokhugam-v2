package com.sprint.deokhugam.auth.adapter.oauth2;

import java.util.Map;

public record KakaoOAuth2UserInfo(Map<String, Object> attributes) implements OAuth2UserInfo {

  @Override
  public String providerUserId() {
    Object id = attributes.get("id");
    return id instanceof Number || id instanceof String ? id.toString() : null;
  }

  @Override
  public String email() {
    return account().get("email") instanceof String value ? value : null;
  }

  @Override
  public boolean emailVerified() {
    Map<?, ?> account = account();
    return Boolean.TRUE.equals(account.get("is_email_valid"))
        && Boolean.TRUE.equals(account.get("is_email_verified"));
  }

  @Override
  public String nickname() {
    Object profile = account().get("profile");
    if (profile instanceof Map<?, ?> values && values.get("nickname") instanceof String name) {
      return name;
    }
    return null;
  }

  private Map<?, ?> account() {
    return attributes.get("kakao_account") instanceof Map<?, ?> values ? values : Map.of();
  }
}
