package com.sprint.deokhugam.user.application.provided.command;

import com.sprint.deokhugam.user.domain.SocialProvider;
import java.util.UUID;

public interface SocialAccountLogin {

  UUID login(Profile profile);

  record Profile(
      SocialProvider provider,
      String providerUserId,
      String email,
      boolean emailVerified,
      String nickname) {}
}
