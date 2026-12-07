package com.sprint.deokhugam.user.domain;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;

public record Password(String password) {

  public Password {
    if (password == null || password.isBlank()) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT, "비밀번호가 비어 있습니다.");
    }
  }

  public static Password to(String value) {
    return new Password(value);
  }
}
