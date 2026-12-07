package com.sprint.deokhugam.auth.adapter.web;

import com.sprint.deokhugam.auth.adapter.web.dto.LoginResponse;
import com.sprint.deokhugam.auth.application.provided.AuthUseCase;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.oauth2.enabled", havingValue = "true")
public class OAuth2TokenController {

  private final AuthUseCase authUseCase;
  private final AuthCookieHelper authCookieHelper;

  @PostMapping("/api/auth/oauth2/token")
  public ResponseEntity<LoginResponse> exchange(@Valid @RequestBody TokenRequest request) {
    return authCookieHelper.loginResponse(authUseCase.exchangeOAuth2Code(request.code()));
  }

  public record TokenRequest(@NotBlank String code) {}
}
