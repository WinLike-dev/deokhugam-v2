package com.sprint.deokhugam.auth.adapter.web.dto;

import com.sprint.deokhugam.auth.application.dto.LoginResult;
import com.sprint.deokhugam.user.adapter.dto.res.UserResponse;

public record LoginResponse(
    String accessToken, String tokenType, long expiresIn, UserResponse user) {

  public static LoginResponse from(LoginResult result) {
    return new LoginResponse(
        result.tokens().accessToken(),
        "Bearer",
        result.tokens().accessExpiresInSeconds(),
        UserResponse.from(result.user()));
  }
}
