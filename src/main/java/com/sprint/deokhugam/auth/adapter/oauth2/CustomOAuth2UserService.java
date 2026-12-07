package com.sprint.deokhugam.auth.adapter.oauth2;

import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.user.application.provided.command.SocialAccountLogin;
import com.sprint.deokhugam.user.application.provided.command.SocialAccountLogin.Profile;
import com.sprint.deokhugam.user.domain.SocialProvider;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.user.OAuth2User;

@RequiredArgsConstructor
public class CustomOAuth2UserService implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

  private final DefaultOAuth2UserService oauth2Users = new DefaultOAuth2UserService();
  private final OidcUserService oidcUsers = new OidcUserService();
  private final SocialAccountLogin socialAccountLogin;

  @Override
  public OAuth2User loadUser(OAuth2UserRequest request) {
    OAuth2User user = oauth2Users.loadUser(request);
    return new OAuth2Principal(link(request, user), user);
  }

  public OidcUser loadOidcUser(OidcUserRequest request) {
    OidcUser user = oidcUsers.loadUser(request);
    return new OidcPrincipal(link(request, user), user);
  }

  private UUID link(OAuth2UserRequest request, OAuth2User user) {
    String registrationId = request.getClientRegistration().getRegistrationId();
    try {
      SocialProvider provider =
          SocialProvider.fromRegistrationId(registrationId)
              .orElseThrow(() -> new BusinessException(AuthErrorCode.OAUTH2_UNSUPPORTED_PROVIDER));
      OAuth2UserInfo info = OAuth2UserInfoFactory.create(provider, user.getAttributes());
      String providerUserId = info.providerUserId();
      if (providerUserId == null || providerUserId.isBlank() || providerUserId.length() > 255) {
        throw new BusinessException(AuthErrorCode.OAUTH2_INVALID_CODE);
      }
      return socialAccountLogin.login(
          new Profile(
              provider, providerUserId, info.email(), info.emailVerified(), info.nickname()));
    } catch (BusinessException e) {
      throw new OAuth2AuthenticationException(new OAuth2Error(e.getErrorCode().getCode()), e);
    } catch (RuntimeException e) {
      throw new OAuth2AuthenticationException(
          new OAuth2Error(AuthErrorCode.OAUTH2_INVALID_CODE.getCode()), e);
    }
  }

  interface SocialPrincipal extends OAuth2User {

    UUID userId();

    OAuth2User delegate();

    @Override
    default String getName() {
      return userId().toString();
    }

    @Override
    default Map<String, Object> getAttributes() {
      return delegate().getAttributes();
    }

    @Override
    default Collection<? extends GrantedAuthority> getAuthorities() {
      return delegate().getAuthorities();
    }
  }

  private record OAuth2Principal(UUID userId, OAuth2User delegate) implements SocialPrincipal {}

  private record OidcPrincipal(UUID userId, OidcUser delegate)
      implements SocialPrincipal, OidcUser {

    @Override
    public Map<String, Object> getClaims() {
      return delegate.getClaims();
    }

    @Override
    public OidcUserInfo getUserInfo() {
      return delegate.getUserInfo();
    }

    @Override
    public OidcIdToken getIdToken() {
      return delegate.getIdToken();
    }
  }
}
