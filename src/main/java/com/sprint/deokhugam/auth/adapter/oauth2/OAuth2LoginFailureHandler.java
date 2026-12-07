package com.sprint.deokhugam.auth.adapter.oauth2;

import com.sprint.deokhugam.auth.application.AuthLoginMetrics;
import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.user.domain.SocialProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.web.util.UriComponentsBuilder;

@RequiredArgsConstructor
public class OAuth2LoginFailureHandler implements AuthenticationFailureHandler {

  private final OAuth2Properties properties;
  private final AuthLoginMetrics metrics;

  @Override
  public void onAuthenticationFailure(
      HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
      throws IOException {
    String path = request.getRequestURI();
    String registrationId = path.substring(path.lastIndexOf('/') + 1);
    SocialProvider provider = SocialProvider.fromRegistrationId(registrationId).orElse(null);
    metrics.recordOAuth2(provider, false);

    String redirect =
        UriComponentsBuilder.fromUri(properties.failureRedirectUri())
            .replaceQueryParam("error", errorCode(provider, exception).getCode())
            .build(true)
            .toUriString();
    response.sendRedirect(redirect);
  }

  private AuthErrorCode errorCode(SocialProvider provider, AuthenticationException exception) {
    if (provider == null) {
      return AuthErrorCode.OAUTH2_UNSUPPORTED_PROVIDER;
    }
    if (exception.getCause() instanceof BusinessException business
        && business.getErrorCode() instanceof AuthErrorCode authError) {
      return authError;
    }
    return AuthErrorCode.OAUTH2_INVALID_CODE;
  }
}
