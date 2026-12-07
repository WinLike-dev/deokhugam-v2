package com.sprint.deokhugam.user.application;

import com.sprint.deokhugam.auth.application.provided.AuthUseCase;
import com.sprint.deokhugam.user.application.provided.command.UserCleanupUseCase;
import com.sprint.deokhugam.user.application.provided.command.UserCommand;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class UserDeletionService {
  private final UserCommand userCommand;
  private final UserCleanupUseCase userCleanupUseCase;
  private final AuthUseCase authUseCase;

  // Redis 폐기에 실패하면 사용자 삭제도 롤백한다
  public void withdraw(UUID userId, UUID requesterId, String accessToken) {
    userCommand.withdraw(userId, requesterId);
    authUseCase.revokeAllSessions(userId, accessToken);
  }

  public void hardDelete(UUID userId) {
    userCleanupUseCase.cleanupUserWithRelatedData(userId);
    authUseCase.revokeAllSessions(userId, null);
  }
}
