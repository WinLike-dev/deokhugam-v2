package com.sprint.deokhugam.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

import com.sprint.deokhugam.auth.application.required.TokenStorePort;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.user.adapter.persistence.UserJpaRepository;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class UserDeletionTransactionTest {
  @Autowired UserDeletionService service;
  @Autowired UserJpaRepository users;
  @MockitoBean TokenStorePort tokenStore;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @DisplayName("Redis 세션 폐기가 실패하면 탈퇴·영구 삭제를 롤백한다")
  void rollbackDeletionWhenRedisFails(boolean hardDelete) {
    User user =
        User.create(
            "삭제실패", Email.to(UUID.randomUUID() + "@example.com"), Password.to("encoded-password"));
    user.initializeRankingStats(LocalDate.now());
    UUID userId = users.saveAndFlush(user).getId();
    doThrow(new RedisConnectionFailureException("연결 실패"))
        .when(tokenStore)
        .revokeAllUserSessions(eq(userId), any());
    try {
      assertThatThrownBy(
              () -> {
                if (hardDelete) {
                  service.hardDelete(userId);
                } else {
                  service.withdraw(userId, userId, null);
                }
              })
          .isInstanceOf(RedisConnectionFailureException.class);

      assertThat(users.findById(userId))
          .isPresent()
          .get()
          .extracting(User::isDeleted)
          .isEqualTo(false);
    } finally {
      users.deleteById(userId);
    }
  }
}
