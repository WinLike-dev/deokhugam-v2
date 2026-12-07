package com.sprint.deokhugam.auth.adapter.oauth2;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class GoogleOAuth2UserInfoTest {

  @Test
  void parsesProfile() {
    var user =
        new GoogleOAuth2UserInfo(
            Map.of(
                "sub",
                "google-id",
                "email",
                "google@example.com",
                "email_verified",
                true,
                "name",
                "독자"));

    assertThat(user.providerUserId()).isEqualTo("google-id");
    assertThat(user.email()).isEqualTo("google@example.com");
    assertThat(user.emailVerified()).isTrue();
    assertThat(user.nickname()).isEqualTo("독자");
  }

  @Test
  void requiresBooleanTrueForVerification() {
    assertThat(new GoogleOAuth2UserInfo(Map.of("email_verified", false)).emailVerified()).isFalse();
    assertThat(new GoogleOAuth2UserInfo(Map.of("email_verified", "true")).emailVerified())
        .isFalse();
    var missing = new GoogleOAuth2UserInfo(Map.of());
    assertThat(missing.emailVerified()).isFalse();
    assertThat(missing.email()).isNull();
    assertThat(missing.nickname()).isNull();
  }
}
