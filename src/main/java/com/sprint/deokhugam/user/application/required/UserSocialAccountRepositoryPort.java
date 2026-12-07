package com.sprint.deokhugam.user.application.required;

import com.sprint.deokhugam.user.domain.SocialProvider;
import com.sprint.deokhugam.user.domain.UserSocialAccount;
import java.util.Optional;

public interface UserSocialAccountRepositoryPort {

  Optional<UserSocialAccount> findByProviderAndProviderUserId(
      SocialProvider provider, String providerUserId);

  void save(UserSocialAccount account);
}
