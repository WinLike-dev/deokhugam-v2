package com.sprint.deokhugam.auth.adapter.oauth2;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.crypto.DirectEncrypter;
import com.sprint.deokhugam.auth.adapter.jwt.JwtProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.web.util.WebUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

public class HttpCookieOAuth2AuthorizationRequestRepository
    implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

  static final String CALLBACK_PATH = "/login/oauth2/code";
  private static final String COOKIE_NAME = "oauth2_request";
  private static final Duration TTL = Duration.ofMinutes(5);
  private static final JWEHeader HEADER = new JWEHeader(JWEAlgorithm.DIR, EncryptionMethod.A256GCM);

  private final JwtProperties jwtProperties;
  private final ObjectMapper objectMapper;
  private final byte[] cookieKey;

  public HttpCookieOAuth2AuthorizationRequestRepository(
      JwtProperties jwtProperties, ObjectMapper objectMapper) {
    this.jwtProperties = jwtProperties;
    this.objectMapper = objectMapper;
    this.cookieKey = deriveCookieKey(jwtProperties.secret());
  }

  @Override
  public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
    Cookie cookie = WebUtils.getCookie(request, COOKIE_NAME);
    String state = request.getParameter(OAuth2ParameterNames.STATE);
    if (cookie == null || state == null) {
      return null;
    }

    try {
      JWEObject encrypted = JWEObject.parse(cookie.getValue());
      if (!JWEAlgorithm.DIR.equals(encrypted.getHeader().getAlgorithm())
          || !EncryptionMethod.A256GCM.equals(encrypted.getHeader().getEncryptionMethod())) {
        return null;
      }
      encrypted.decrypt(new DirectDecrypter(cookieKey));
      StoredRequest saved =
          objectMapper.readValue(encrypted.getPayload().toString(), StoredRequest.class);
      if (!state.equals(saved.state())
          || Instant.now().getEpochSecond() >= saved.expiresAt()
          || !request.getRequestURI().equals(URI.create(saved.redirectUri()).getRawPath())) {
        return null;
      }
      return saved.toAuthorizationRequest();
    } catch (ParseException | JOSEException | JacksonException e) {
      return null;
    }
  }

  @Override
  public void saveAuthorizationRequest(
      OAuth2AuthorizationRequest authorizationRequest,
      HttpServletRequest request,
      HttpServletResponse response) {
    if (authorizationRequest == null) {
      addCookie(request, response, "", Duration.ZERO);
      return;
    }

    StoredRequest saved =
        new StoredRequest(
            authorizationRequest.getAuthorizationUri(),
            authorizationRequest.getClientId(),
            authorizationRequest.getRedirectUri(),
            authorizationRequest.getScopes(),
            authorizationRequest.getState(),
            authorizationRequest.getAdditionalParameters(),
            authorizationRequest.getAttributes(),
            Instant.now().plus(TTL).getEpochSecond());
    try {
      JWEObject encrypted =
          new JWEObject(HEADER, new Payload(objectMapper.writeValueAsString(saved)));
      encrypted.encrypt(new DirectEncrypter(cookieKey));
      addCookie(request, response, encrypted.serialize(), TTL);
    } catch (JOSEException e) {
      throw new IllegalStateException("소셜 로그인 요청을 암호화할 수 없습니다.", e);
    }
  }

  @Override
  public OAuth2AuthorizationRequest removeAuthorizationRequest(
      HttpServletRequest request, HttpServletResponse response) {
    OAuth2AuthorizationRequest saved = loadAuthorizationRequest(request);
    if (saved != null) {
      addCookie(request, response, "", Duration.ZERO);
    }
    return saved;
  }

  private void addCookie(
      HttpServletRequest request, HttpServletResponse response, String value, Duration maxAge) {
    ResponseCookie cookie =
        ResponseCookie.from(COOKIE_NAME, value)
            .httpOnly(true)
            .secure(jwtProperties.cookieSecure())
            .sameSite("Lax")
            .path(request.getContextPath() + CALLBACK_PATH)
            .maxAge(maxAge)
            .build();
    response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
  }

  private static byte[] deriveCookieKey(String secret) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return mac.doFinal("oauth2-authorization-request".getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("소셜 로그인 쿠키 키를 생성할 수 없습니다.", e);
    }
  }

  private record StoredRequest(
      String authorizationUri,
      String clientId,
      String redirectUri,
      Set<String> scopes,
      String state,
      Map<String, Object> additionalParameters,
      Map<String, Object> attributes,
      long expiresAt) {

    OAuth2AuthorizationRequest toAuthorizationRequest() {
      return OAuth2AuthorizationRequest.authorizationCode()
          .authorizationUri(authorizationUri)
          .clientId(clientId)
          .redirectUri(redirectUri)
          .scopes(scopes)
          .state(state)
          .additionalParameters(additionalParameters)
          .attributes(attributes)
          .build();
    }
  }
}
