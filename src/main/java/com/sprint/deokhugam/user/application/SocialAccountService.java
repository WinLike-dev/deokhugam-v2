package com.sprint.deokhugam.user.application;

import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.user.application.provided.command.SocialAccountLogin;
import com.sprint.deokhugam.user.application.required.UserRepositoryPort;
import com.sprint.deokhugam.user.application.required.UserSocialAccountRepositoryPort;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.UserSocialAccount;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class SocialAccountService implements SocialAccountLogin {

  private static final int MAX_ATTEMPTS = 3;
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  private final UserRepositoryPort users;
  private final UserSocialAccountRepositoryPort socialAccounts;
  private final TransactionTemplate transaction;

  public SocialAccountService(
      UserRepositoryPort users,
      UserSocialAccountRepositoryPort socialAccounts,
      PlatformTransactionManager transactionManager) {
    this.users = users;
    this.socialAccounts = socialAccounts;
    this.transaction = new TransactionTemplate(transactionManager);
    this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Override
  public UUID login(Profile profile) {
    for (int attempt = 1; ; attempt++) {
      try {
        return transaction.execute(status -> findOrLink(profile));
      } catch (DataIntegrityViolationException e) {
        // 이메일·소셜 ID 경합으로 롤백되면 새 트랜잭션에서 먼저 커밋된 연동을 조회한다
        if (attempt == MAX_ATTEMPTS
            || !(e.getMostSpecificCause() instanceof SQLException sql)
            || !"23505".equals(sql.getSQLState())) {
          throw e;
        }
      }
    }
  }

  private UUID findOrLink(Profile profile) {
    return socialAccounts
        .findByProviderAndProviderUserId(profile.provider(), profile.providerUserId())
        .map(UserSocialAccount::getUser)
        .map(this::requireActive)
        .orElseGet(() -> linkByEmail(profile))
        .getId();
  }

  private User linkByEmail(Profile profile) {
    if (profile.email() == null || profile.email().isBlank()) {
      throw new BusinessException(AuthErrorCode.OAUTH2_EMAIL_REQUIRED);
    }

    Email email = Email.to(profile.email().strip());
    User existingUser = users.findByEmail(email).map(this::requireActive).orElse(null);
    if (!profile.emailVerified()) {
      throw new BusinessException(AuthErrorCode.OAUTH2_EMAIL_NOT_VERIFIED);
    }
    // 공급자가 이메일을 검증했더라도 비밀번호 로컬 계정은 자동으로 넘겨주지 않는다
    if (existingUser != null && existingUser.hasLocalPassword()) {
      throw new BusinessException(AuthErrorCode.OAUTH2_LOCAL_ACCOUNT_CONFLICT);
    }

    User user = existingUser;
    if (user == null) {
      user = User.createSocial(profile.nickname(), email);
      user.initializeRankingStats(LocalDate.now(SEOUL));
      user = users.save(user);
    }
    socialAccounts.save(new UserSocialAccount(user, profile.provider(), profile.providerUserId()));
    return user;
  }

  private User requireActive(User user) {
    if (user.isDeleted()) {
      throw new BusinessException(AuthErrorCode.OAUTH2_WITHDRAWN_ACCOUNT);
    }
    return user;
  }
}
