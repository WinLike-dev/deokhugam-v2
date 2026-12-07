package com.sprint.deokhugam.auth.adapter.web;

import com.sprint.deokhugam.auth.adapter.web.dto.LoginRequest;
import com.sprint.deokhugam.auth.adapter.web.dto.LoginResponse;
import com.sprint.deokhugam.auth.application.dto.LoginResult;
import com.sprint.deokhugam.auth.application.provided.AuthUseCase;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.ErrorCode;
import com.sprint.deokhugam.common.exception.ErrorResponse;
import jakarta.validation.Valid;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

  private static final String BEARER_PREFIX = "Bearer ";

  private final AuthUseCase authUseCase;
  private final AuthCookieHelper authCookieHelper;

  @PostMapping("/login")
  public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
    LoginResult result = authUseCase.login(request.email(), request.password());
    ResponseCookie refreshCookie =
        authCookieHelper.createRefreshTokenCookie(
            result.tokens().refreshToken(), result.tokens().refreshExpiresInSeconds());

    return ResponseEntity.ok()
        .header(HttpHeaders.SET_COOKIE, refreshCookie.toString())
        .body(LoginResponse.from(result));
  }

  @PostMapping("/reissue")
  public ResponseEntity<?> reissue(
      @CookieValue(name = AuthCookieHelper.REFRESH_TOKEN_COOKIE, required = false)
          String refreshToken) {
    try {
      LoginResult result = authUseCase.reissue(refreshToken);
      ResponseCookie nextCookie =
          authCookieHelper.createRefreshTokenCookie(
              result.tokens().refreshToken(), result.tokens().refreshExpiresInSeconds());
      return ResponseEntity.ok()
          .header(HttpHeaders.SET_COOKIE, nextCookie.toString())
          .body(LoginResponse.from(result));
    } catch (BusinessException e) {
      ErrorCode code = e.getErrorCode();
      return ResponseEntity.status(code.getStatus())
          .header(HttpHeaders.SET_COOKIE, authCookieHelper.expireRefreshTokenCookie().toString())
          .body(new ErrorResponse(code.getCode(), code.getMessage(), Map.of()));
    }
  }

  @PostMapping("/logout")
  public ResponseEntity<Void> logout(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authHeader,
      @CookieValue(name = AuthCookieHelper.REFRESH_TOKEN_COOKIE, required = false)
          String refreshToken) {
    authUseCase.logout(extractBearerToken(authHeader), refreshToken);
    return ResponseEntity.noContent()
        .header(HttpHeaders.SET_COOKIE, authCookieHelper.expireRefreshTokenCookie().toString())
        .build();
  }

  public static String extractBearerToken(String authHeader) {
    if (authHeader != null && authHeader.startsWith(BEARER_PREFIX)) {
      return authHeader.substring(BEARER_PREFIX.length()).trim();
    }
    return null;
  }
}
