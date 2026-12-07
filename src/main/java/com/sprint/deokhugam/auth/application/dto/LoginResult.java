package com.sprint.deokhugam.auth.application.dto;

import com.sprint.deokhugam.auth.domain.TokenPair;
import com.sprint.deokhugam.user.application.dto.result.UserResult;

public record LoginResult(UserResult user, TokenPair tokens) {}
