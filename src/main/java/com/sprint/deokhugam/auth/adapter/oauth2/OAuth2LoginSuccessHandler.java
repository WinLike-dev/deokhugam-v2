package com.sprint.deokhugam.auth.adapter.oauth2;

import com.sprint.deokhugam.auth.adapter.oauth2.CustomOAuth2UserService.SocialPrincipal;
import com.sprint.deokhugam.auth.application.required.OAuth2CodeStorePort;
import com.sprint.deokhugam.user.domain.SocialProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.web.util.UriComponentsBuilder;

@RequiredArgsConstructor
public class OAuth2LoginSuccessHandler implements AuthenticationSuccessHandler {

  private final OAuth2CodeStorePort codes;
  private final OAuth2Properties properties;
  private final OAuth2LoginFailureHandler failureHandler;

  @Override
  public void onAuthenticationSuccess(
      HttpServletRequest request, HttpServletResponse response, Authentication authentication)
      throws IOException {
    OAuth2AuthenticationToken token = (OAuth2AuthenticationToken) authentication;
    SocialPrincipal principal = (SocialPrincipal) token.getPrincipal();
    SocialProvider provider =
        SocialProvider.fromRegistrationId(token.getAuthorizedClientRegistrationId()).orElseThrow();

    String code;
    try {
      code = codes.issueCode(principal.userId(), provider, properties.codeTtl());
    } catch (RuntimeException e) {
      failureHandler.onAuthenticationFailure(
          request, response, new AuthenticationServiceException("소셜 로그인 코드 발급 실패", e));
      return;
    }

    String redirect =
        UriComponentsBuilder.fromUri(properties.redirectUri())
            .replaceQueryParam("code", code)
            .build(true)
            .toUriString();
    response.sendRedirect(redirect);
  }
}
