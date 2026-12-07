package com.sprint.deokhugam.auth.adapter.oauth2;

import com.sprint.deokhugam.user.domain.SocialProvider;
import java.util.Map;

final class OAuth2UserInfoFactory {

  private OAuth2UserInfoFactory() {}

  static OAuth2UserInfo create(SocialProvider provider, Map<String, Object> attributes) {
    return switch (provider) {
      case GOOGLE -> new GoogleOAuth2UserInfo(attributes);
      case KAKAO -> new KakaoOAuth2UserInfo(attributes);
    };
  }
}
