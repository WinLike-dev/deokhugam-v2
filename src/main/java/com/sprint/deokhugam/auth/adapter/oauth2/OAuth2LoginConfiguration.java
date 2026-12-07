package com.sprint.deokhugam.auth.adapter.oauth2;

import com.sprint.deokhugam.auth.adapter.jwt.JwtProperties;
import com.sprint.deokhugam.auth.application.AuthLoginMetrics;
import com.sprint.deokhugam.auth.application.required.OAuth2CodeStorePort;
import com.sprint.deokhugam.user.application.provided.command.SocialAccountLogin;
import com.sprint.deokhugam.user.domain.SocialProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.util.Assert;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.oauth2.enabled", havingValue = "true")
@EnableConfigurationProperties(OAuth2Properties.class)
@RequiredArgsConstructor
public class OAuth2LoginConfiguration {

  private final OAuth2Properties properties;
  private final JwtProperties jwtProperties;
  private final ObjectMapper objectMapper;
  private final SocialAccountLogin socialAccountLogin;
  private final OAuth2CodeStorePort codes;
  private final AuthLoginMetrics metrics;

  @Bean
  ClientRegistrationRepository clientRegistrationRepository() {
    Assert.hasText(properties.googleClientSecret(), "GOOGLE_CLIENT_SECRET 설정이 필요합니다.");
    Assert.hasText(properties.kakaoClientSecret(), "KAKAO_CLIENT_SECRET 설정이 필요합니다.");
    ClientRegistration google =
        CommonOAuth2Provider.GOOGLE
            .getBuilder(SocialProvider.GOOGLE.getRegistrationId())
            .clientId(properties.googleClientId())
            .clientSecret(properties.googleClientSecret())
            .issuerUri("https://accounts.google.com")
            .clientSettings(
                ClientRegistration.ClientSettings.builder().requireProofKey(true).build())
            .build();
    ClientRegistration kakao =
        ClientRegistration.withRegistrationId(SocialProvider.KAKAO.getRegistrationId())
            .clientName("Kakao")
            .clientId(properties.kakaoClientId())
            .clientSecret(properties.kakaoClientSecret())
            .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
            .scope("account_email", "profile_nickname")
            .authorizationUri("https://kauth.kakao.com/oauth/authorize")
            .tokenUri("https://kauth.kakao.com/oauth/token")
            .userInfoUri("https://kapi.kakao.com/v2/user/me")
            .userNameAttributeName("id")
            .build();
    return new InMemoryClientRegistrationRepository(google, kakao);
  }

  public void configure(HttpSecurity http) {
    var authorizationRequests =
        new HttpCookieOAuth2AuthorizationRequestRepository(jwtProperties, objectMapper);
    var users = new CustomOAuth2UserService(socialAccountLogin);
    var failureHandler = new OAuth2LoginFailureHandler(properties, metrics);
    var successHandler = new OAuth2LoginSuccessHandler(codes, properties, failureHandler);
    http.oauth2Login(
        oauth -> {
          oauth
              .authorizationEndpoint(
                  endpoint -> endpoint.authorizationRequestRepository(authorizationRequests))
              .userInfoEndpoint(
                  endpoint -> endpoint.userService(users).oidcUserService(users::loadOidcUser))
              .authorizedClientRepository(new LoginOnlyAuthorizedClientRepository())
              .securityContextRepository(new NullSecurityContextRepository())
              .successHandler(successHandler)
              .failureHandler(failureHandler);
          oauth.withObjectPostProcessor(
              new ObjectPostProcessor<OAuth2AuthorizationRequestRedirectFilter>() {
                @Override
                public <T extends OAuth2AuthorizationRequestRedirectFilter> T postProcess(
                    T filter) {
                  filter.setAuthenticationFailureHandler(failureHandler);
                  return filter;
                }
              });
        });
  }

  // 공급자 토큰은 사용자 정보 조회에만 사용한다
  private static class LoginOnlyAuthorizedClientRepository
      implements OAuth2AuthorizedClientRepository {

    @Override
    public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(
        String registrationId, Authentication principal, HttpServletRequest request) {
      return null;
    }

    @Override
    public void saveAuthorizedClient(
        OAuth2AuthorizedClient client,
        Authentication principal,
        HttpServletRequest request,
        HttpServletResponse response) {}

    @Override
    public void removeAuthorizedClient(
        String registrationId,
        Authentication principal,
        HttpServletRequest request,
        HttpServletResponse response) {}
  }
}
