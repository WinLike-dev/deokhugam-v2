package com.sprint.deokhugam.auth.application.provided;

import com.sprint.deokhugam.auth.application.dto.LoginResult;

public interface AuthUseCase {

  LoginResult login(String email, String password);
}
