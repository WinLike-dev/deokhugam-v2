package com.sprint.deokhugam.auth.adapter.oauth2;

import java.util.Map;

public record GoogleOAuth2UserInfo(Map<String, Object> attributes) implements OAuth2UserInfo {

  @Override
  public String providerUserId() {
    return attributes.get("sub") instanceof String value ? value : null;
  }

  @Override
  public String email() {
    return attributes.get("email") instanceof String value ? value : null;
  }

  @Override
  public boolean emailVerified() {
    return Boolean.TRUE.equals(attributes.get("email_verified"));
  }

  @Override
  public String nickname() {
    return attributes.get("name") instanceof String value ? value : null;
  }
}
