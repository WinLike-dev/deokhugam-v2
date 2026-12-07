package com.sprint.deokhugam.auth.adapter.oauth2;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class KakaoOAuth2UserInfoTest {

  @Test
  void parsesNestedProfileAndLongId() {
    var user =
        new KakaoOAuth2UserInfo(
            Map.of(
                "id",
                12345678901234567L,
                "kakao_account",
                Map.of("email", "kakao@example.com", "profile", Map.of("nickname", "독자"))));

    assertThat(user.providerUserId()).isEqualTo("12345678901234567");
    assertThat(user.email()).isEqualTo("kakao@example.com");
    assertThat(user.nickname()).isEqualTo("독자");
  }

  @ParameterizedTest
  @CsvSource({"true,true,true", "true,false,false", "false,true,false", "false,false,false"})
  void requiresBothVerificationFlags(boolean valid, boolean verified, boolean expected) {
    var user =
        new KakaoOAuth2UserInfo(
            Map.of(
                "kakao_account", Map.of("is_email_valid", valid, "is_email_verified", verified)));

    assertThat(user.emailVerified()).isEqualTo(expected);
  }

  @Test
  void allowsMissingConsentAttributes() {
    var user = new KakaoOAuth2UserInfo(Map.of("id", 42L));

    assertThat(user.email()).isNull();
    assertThat(user.nickname()).isNull();
    assertThat(user.emailVerified()).isFalse();
  }
}
