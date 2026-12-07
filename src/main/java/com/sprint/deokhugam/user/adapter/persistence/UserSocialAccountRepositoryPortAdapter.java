package com.sprint.deokhugam.user.adapter.persistence;

import com.sprint.deokhugam.user.application.required.UserSocialAccountRepositoryPort;
import com.sprint.deokhugam.user.domain.SocialProvider;
import com.sprint.deokhugam.user.domain.UserSocialAccount;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class UserSocialAccountRepositoryPortAdapter implements UserSocialAccountRepositoryPort {

  private final UserSocialAccountJpaRepository repository;

  @Override
  public Optional<UserSocialAccount> findByProviderAndProviderUserId(
      SocialProvider provider, String providerUserId) {
    return repository.findByProviderAndProviderUserId(provider, providerUserId);
  }

  @Override
  public void save(UserSocialAccount account) {
    repository.saveAndFlush(account);
  }
}
