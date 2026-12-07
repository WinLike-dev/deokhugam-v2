package com.sprint.deokhugam.auth.adapter.web;

import com.sprint.deokhugam.auth.adapter.jwt.JwtProperties;
import com.sprint.deokhugam.auth.adapter.web.dto.LoginResponse;
import com.sprint.deokhugam.auth.application.dto.LoginResult;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AuthCookieHelper {

  public static final String REFRESH_TOKEN_COOKIE = "refresh_token";
  private static final String COOKIE_PATH = "/api/auth";

  private final JwtProperties jwtProperties;

  ResponseEntity<LoginResponse> loginResponse(LoginResult result) {
    ResponseCookie cookie =
        createRefreshTokenCookie(
            result.tokens().refreshToken(), result.tokens().refreshExpiresInSeconds());
    return ResponseEntity.ok()
        .header(HttpHeaders.SET_COOKIE, cookie.toString())
        .body(LoginResponse.from(result));
  }

  public ResponseCookie createRefreshTokenCookie(String refreshToken, long maxAgeSeconds) {
    return ResponseCookie.from(REFRESH_TOKEN_COOKIE, refreshToken)
        .httpOnly(true)
        .secure(jwtProperties.cookieSecure())
        .sameSite("Lax")
        .path(COOKIE_PATH)
        .maxAge(Duration.ofSeconds(maxAgeSeconds))
        .build();
  }

  public ResponseCookie expireRefreshTokenCookie() {
    return ResponseCookie.from(REFRESH_TOKEN_COOKIE, "")
        .httpOnly(true)
        .secure(jwtProperties.cookieSecure())
        .sameSite("Lax")
        .path(COOKIE_PATH)
        .maxAge(Duration.ZERO)
        .build();
  }
}
