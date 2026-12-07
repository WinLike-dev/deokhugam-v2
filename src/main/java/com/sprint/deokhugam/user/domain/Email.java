package com.sprint.deokhugam.user.domain;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import java.util.regex.Pattern;

public record Email(String value) {

  private static final Pattern FORMAT = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

  public Email {
    if (value == null || value.isBlank() || !FORMAT.matcher(value).matches()) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT, "이메일 형식이 올바르지 않습니다.");
    }
  }

  public static Email to(String value) {
    return new Email(value);
  }
}
