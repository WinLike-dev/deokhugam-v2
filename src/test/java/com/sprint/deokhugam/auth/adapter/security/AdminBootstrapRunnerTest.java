package com.sprint.deokhugam.auth.adapter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sprint.deokhugam.user.application.required.PasswordHasher;
import com.sprint.deokhugam.user.application.required.UserRepositoryPort;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Role;
import com.sprint.deokhugam.user.domain.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class AdminBootstrapRunnerTest {

  private final UserRepositoryPort userRepositoryPort = mock(UserRepositoryPort.class);
  private final PasswordHasher passwordHasher = mock(PasswordHasher.class);
  private final TransactionTemplate transactionTemplate = new TransactionTemplate(noOpTxManager());

  private static PlatformTransactionManager noOpTxManager() {
    return new PlatformTransactionManager() {
      @Override
      public TransactionStatus getTransaction(TransactionDefinition definition) {
        return new SimpleTransactionStatus();
      }

      @Override
      public void commit(TransactionStatus status) {}

      @Override
      public void rollback(TransactionStatus status) {}
    };
  }

  @Test
  @DisplayName("관리자 이메일이 없으면 ADMIN 역할 계정을 1회 생성한다")
  void createsAdminWhenAbsent() {
    AdminBootstrapProperties props =
        new AdminBootstrapProperties(true, "admin@deokhugam.local", "관리자", "Admin1234!");
    when(userRepositoryPort.existsByEmail(Email.to("admin@deokhugam.local"))).thenReturn(false);
    when(passwordHasher.hash("Admin1234!")).thenReturn("hashed-admin-password");

    AdminBootstrapRunner runner =
        new AdminBootstrapRunner(props, userRepositoryPort, passwordHasher, transactionTemplate);
    runner.run(new DefaultApplicationArguments());

    ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
    verify(userRepositoryPort).save(captor.capture());
    assertThat(captor.getValue().getRole()).isEqualTo(Role.ADMIN);
    assertThat(captor.getValue().getEmail().value()).isEqualTo("admin@deokhugam.local");
  }

  @Test
  @DisplayName("이미 관리자 이메일이 존재하면 중복 생성하지 않는다")
  void skipsWhenAlreadyExists() {
    AdminBootstrapProperties props =
        new AdminBootstrapProperties(true, "admin@deokhugam.local", "관리자", "Admin1234!");
    when(userRepositoryPort.existsByEmail(Email.to("admin@deokhugam.local"))).thenReturn(true);

    AdminBootstrapRunner runner =
        new AdminBootstrapRunner(props, userRepositoryPort, passwordHasher, transactionTemplate);
    runner.run(new DefaultApplicationArguments());

    verify(userRepositoryPort, never()).save(any());
  }
}
