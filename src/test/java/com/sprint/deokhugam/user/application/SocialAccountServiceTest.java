package com.sprint.deokhugam.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.user.application.provided.command.SocialAccountLogin.Profile;
import com.sprint.deokhugam.user.application.required.UserRepositoryPort;
import com.sprint.deokhugam.user.application.required.UserSocialAccountRepositoryPort;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.Role;
import com.sprint.deokhugam.user.domain.SocialProvider;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.UserSocialAccount;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class SocialAccountServiceTest {

  private static final Email EMAIL = Email.to("reader@example.com");
  private static final String GOOGLE_ID = "google-id";
  private static final String KAKAO_ID = "42";

  private final UserRepositoryPort users = mock(UserRepositoryPort.class);
  private final UserSocialAccountRepositoryPort accounts =
      mock(UserSocialAccountRepositoryPort.class);
  private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
  private final SocialAccountService service =
      new SocialAccountService(users, accounts, transactions);

  @BeforeEach
  void startTransaction() {
    when(transactions.getTransaction(any()))
        .thenAnswer(invocation -> new SimpleTransactionStatus());
  }

  @Test
  void registersPasswordlessUserWithRankingAndShortNickname() {
    UUID userId = UUID.randomUUID();
    when(users.save(any())).thenAnswer(invocation -> assignId(invocation.getArgument(0), userId));
    String nickname = "  " + "가".repeat(24);

    assertThat(service.login(google(true, nickname))).isEqualTo(userId);

    var saved = captureAccounts().getFirst();
    assertThat(saved.getProvider()).isEqualTo(SocialProvider.GOOGLE);
    assertThat(saved.getProviderUserId()).isEqualTo(GOOGLE_ID);
    assertThat(saved.getUser().getNickname()).isEqualTo(nickname.strip().substring(0, 20));
    assertThat(saved.getUser().getPassword()).isNull();
    assertThat(saved.getUser().getRole()).isEqualTo(Role.USER);
    assertThat(
            saved
                .getUser()
                .getRankingStats()
                .current()
                .daily()
                .covers(LocalDate.now(ZoneId.of("Asia/Seoul"))))
        .isTrue();
  }

  @Test
  void replacesBlankNickname() {
    when(users.save(any()))
        .thenAnswer(invocation -> assignId(invocation.getArgument(0), UUID.randomUUID()));

    service.login(google(true, " \t "));

    assertThat(captureAccounts().getFirst().getUser().getNickname()).isEqualTo("덕후");
  }

  @Test
  void linksBothProvidersToExistingPasswordlessAccount() {
    User social = socialUser();
    when(users.findByEmail(EMAIL)).thenReturn(Optional.of(social));

    assertThat(service.login(google(true, "다른 이름"))).isEqualTo(social.getId());
    assertThat(
            service.login(new Profile(SocialProvider.KAKAO, KAKAO_ID, EMAIL.value(), true, null)))
        .isEqualTo(social.getId());

    assertThat(captureAccounts())
        .extracting(UserSocialAccount::getProvider)
        .containsExactly(SocialProvider.GOOGLE, SocialProvider.KAKAO);
    verify(users, never()).save(any());
    assertThat(social.getNickname()).isEqualTo("소셜 사용자");
    assertThat(social.getPassword()).isNull();
  }

  @Test
  void blocksLinkingToEmailOwnedByPasswordAccount() {
    User local = localUser();
    when(users.findByEmail(EMAIL)).thenReturn(Optional.of(local));

    assertError(google(true, "다른 이름"), AuthErrorCode.OAUTH2_LOCAL_ACCOUNT_CONFLICT);
    verify(accounts, never()).save(any());
    verify(users, never()).save(any());
    assertThat(local.getPassword()).isNotNull();
  }

  @Test
  void blocksUnverifiedEmailForExistingAndNewAccounts() {
    when(users.findByEmail(EMAIL))
        .thenReturn(Optional.of(localUser()))
        .thenReturn(Optional.empty());

    assertError(google(false, "독자"), AuthErrorCode.OAUTH2_EMAIL_NOT_VERIFIED);
    assertError(google(false, "독자"), AuthErrorCode.OAUTH2_EMAIL_NOT_VERIFIED);
    verify(users, never()).save(any());
    verify(accounts, never()).save(any());
  }

  @Test
  void blocksWithdrawnEmailEvenWithoutVerification() {
    User withdrawn = localUser();
    withdrawn.softDelete();
    when(users.findByEmail(EMAIL)).thenReturn(Optional.of(withdrawn));

    assertError(google(false, null), AuthErrorCode.OAUTH2_WITHDRAWN_ACCOUNT);
    verify(accounts, never()).save(any());
  }

  @Test
  void linkedIdentityLogsInWithoutEmailUntilWithdrawal() {
    User user = localUser();
    var link = new UserSocialAccount(user, SocialProvider.GOOGLE, GOOGLE_ID);
    when(accounts.findByProviderAndProviderUserId(SocialProvider.GOOGLE, GOOGLE_ID))
        .thenReturn(Optional.of(link));
    var profile = new Profile(SocialProvider.GOOGLE, GOOGLE_ID, null, false, null);

    assertThat(service.login(profile)).isEqualTo(user.getId());
    user.softDelete();
    assertError(profile, AuthErrorCode.OAUTH2_WITHDRAWN_ACCOUNT);
    verify(users, never()).findByEmail(any());
  }

  @Test
  void rejectsMissingEmailOnFirstLogin() {
    assertError(
        new Profile(SocialProvider.GOOGLE, GOOGLE_ID, "  ", false, null),
        AuthErrorCode.OAUTH2_EMAIL_REQUIRED);
    verify(users, never()).findByEmail(any());
    verify(accounts, never()).save(any());
  }

  @Test
  void retriesUniqueConstraintFailureAndUsesCommittedLink() {
    User winner = localUser();
    var link = new UserSocialAccount(winner, SocialProvider.GOOGLE, GOOGLE_ID);
    when(accounts.findByProviderAndProviderUserId(SocialProvider.GOOGLE, GOOGLE_ID))
        .thenReturn(Optional.empty())
        .thenReturn(Optional.of(link));
    when(users.save(any()))
        .thenThrow(new DataIntegrityViolationException("duplicate", new SQLException("", "23505")));

    assertThat(service.login(google(true, null))).isEqualTo(winner.getId());
    verify(transactions).rollback(any());
    verify(transactions).commit(any());
  }

  private Profile google(boolean verified, String nickname) {
    return new Profile(SocialProvider.GOOGLE, GOOGLE_ID, EMAIL.value(), verified, nickname);
  }

  private User localUser() {
    return assignId(User.create("기존 사용자", EMAIL, Password.to("encoded")), UUID.randomUUID());
  }

  private User socialUser() {
    return assignId(User.createSocial("소셜 사용자", EMAIL), UUID.randomUUID());
  }

  private User assignId(User user, UUID id) {
    ReflectionTestUtils.setField(user, "id", id);
    return user;
  }

  private List<UserSocialAccount> captureAccounts() {
    var captor = ArgumentCaptor.forClass(UserSocialAccount.class);
    verify(accounts, atLeastOnce()).save(captor.capture());
    return captor.getAllValues();
  }

  private void assertError(Profile profile, AuthErrorCode errorCode) {
    assertThatThrownBy(() -> service.login(profile))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(errorCode);
  }
}
