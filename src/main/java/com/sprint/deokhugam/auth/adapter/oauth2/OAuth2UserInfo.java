package com.sprint.deokhugam.auth.adapter.oauth2;

public interface OAuth2UserInfo {

  String providerUserId();

  String email();

  boolean emailVerified();

  String nickname();
}
