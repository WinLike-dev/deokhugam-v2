package com.sprint.deokhugam.auth.domain;

import com.sprint.deokhugam.common.exception.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum AuthErrorCode implements ErrorCode {
  UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "AUTH_UNAUTHORIZED", "인증이 필요합니다."),
  INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "AUTH_INVALID_TOKEN", "유효하지 않거나 만료된 토큰입니다."),
  TOKEN_REUSE_DETECTED(
      HttpStatus.UNAUTHORIZED,
      "AUTH_TOKEN_REUSE_DETECTED",
      "토큰 재사용이 감지되어 세션이 만료되었습니다. 다시 로그인해 주세요."),
  FORBIDDEN(HttpStatus.FORBIDDEN, "AUTH_FORBIDDEN", "접근 권한이 없습니다.");

  private final HttpStatus status;
  private final String code;
  private final String message;
}
