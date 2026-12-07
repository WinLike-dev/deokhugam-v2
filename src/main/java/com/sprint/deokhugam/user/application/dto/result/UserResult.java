package com.sprint.deokhugam.user.application.dto.result;

import com.sprint.deokhugam.user.domain.Role;
import com.sprint.deokhugam.user.domain.User;
import java.time.Instant;
import java.util.UUID;

public record UserResult(UUID id, String email, String nickname, Role role, Instant createdAt) {

  public UserResult(UUID id, String email, String nickname, Instant createdAt) {
    this(id, email, nickname, Role.USER, createdAt);
  }

  public static UserResult from(User user) {
    return new UserResult(
        user.getId(),
        user.getEmail().value(),
        user.getNickname(),
        user.getRole(),
        user.getCreatedAt());
  }
}
