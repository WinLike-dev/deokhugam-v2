package com.sprint.deokhugam.user.adapter.persistence;

import com.sprint.deokhugam.user.domain.SocialProvider;
import com.sprint.deokhugam.user.domain.UserSocialAccount;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserSocialAccountJpaRepository extends JpaRepository<UserSocialAccount, UUID> {

  @EntityGraph(attributePaths = "user")
  Optional<UserSocialAccount> findByProviderAndProviderUserId(
      SocialProvider provider, String providerUserId);
}
