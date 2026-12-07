package com.sprint.deokhugam.auth.adapter.security;

import com.sprint.deokhugam.user.application.required.PasswordHasher;
import com.sprint.deokhugam.user.application.required.UserRepositoryPort;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import java.time.LocalDate;
import java.time.ZoneId;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

// dev·test 환경에서 설정이 켜진 경우에만 초기 관리자 계정을 1회 생성한다
@Slf4j
@Component
@ConditionalOnProperty(name = "app.security.bootstrap-admin.enabled", havingValue = "true")
@RequiredArgsConstructor
public class AdminBootstrapRunner implements ApplicationRunner {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  private final AdminBootstrapProperties properties;
  private final UserRepositoryPort userRepositoryPort;
  private final PasswordHasher passwordHasher;
  private final TransactionTemplate transactionTemplate;

  @Override
  public void run(ApplicationArguments args) {
    Email email = Email.to(properties.email());
    transactionTemplate.executeWithoutResult(
        status -> {
          if (userRepositoryPort.existsByEmail(email)) {
            return;
          }
          Password encoded = Password.to(passwordHasher.hash(properties.password()));
          User admin = User.createAdmin(properties.nickname(), email, encoded);
          admin.initializeRankingStats(LocalDate.now(SEOUL));
          userRepositoryPort.save(admin);
          log.info("초기 관리자 계정 생성: {}", email.value());
        });
  }
}
