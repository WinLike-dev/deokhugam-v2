package com.sprint.deokhugam.auth.adapter.web;

import com.sprint.deokhugam.auth.adapter.web.dto.LoginRequest;
import com.sprint.deokhugam.auth.adapter.web.dto.LoginResponse;
import com.sprint.deokhugam.auth.application.dto.LoginResult;
import com.sprint.deokhugam.auth.application.provided.AuthUseCase;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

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
}
