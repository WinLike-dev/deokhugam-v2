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
  FORBIDDEN(HttpStatus.FORBIDDEN, "AUTH_FORBIDDEN", "접근 권한이 없습니다."),
  SOCIAL_ACCOUNT_ONLY(HttpStatus.BAD_REQUEST, "AUTH_SOCIAL_ACCOUNT_ONLY", "소셜 로그인으로 가입한 계정입니다."),
  OAUTH2_INVALID_CODE(
      HttpStatus.UNAUTHORIZED, "AUTH_OAUTH2_INVALID_CODE", "유효하지 않거나 만료된 소셜 로그인 코드입니다."),
  OAUTH2_UNSUPPORTED_PROVIDER(
      HttpStatus.BAD_REQUEST, "AUTH_OAUTH2_UNSUPPORTED_PROVIDER", "지원하지 않는 소셜 로그인 제공자입니다."),
  OAUTH2_EMAIL_REQUIRED(
      HttpStatus.BAD_REQUEST, "AUTH_OAUTH2_EMAIL_REQUIRED", "소셜 로그인에 이메일이 필요합니다."),
  OAUTH2_EMAIL_NOT_VERIFIED(
      HttpStatus.FORBIDDEN, "AUTH_OAUTH2_EMAIL_NOT_VERIFIED", "소셜 계정의 이메일 인증이 필요합니다."),
  OAUTH2_WITHDRAWN_ACCOUNT(
      HttpStatus.FORBIDDEN, "AUTH_OAUTH2_WITHDRAWN_ACCOUNT", "탈퇴한 계정은 소셜 로그인할 수 없습니다."),
  OAUTH2_LOCAL_ACCOUNT_CONFLICT(
      HttpStatus.CONFLICT,
      "AUTH_OAUTH2_LOCAL_ACCOUNT_CONFLICT",
      "이미 비밀번호로 가입된 이메일입니다. 기존 계정으로 로그인하세요.");

  private final HttpStatus status;
  private final String code;
  private final String message;
}
