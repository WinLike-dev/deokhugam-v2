package com.sprint.deokhugam.user.application;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.user.application.dto.command.RegisterUserCommand;
import com.sprint.deokhugam.user.application.dto.result.UserResult;
import com.sprint.deokhugam.user.application.provided.command.UserActivityCommand;
import com.sprint.deokhugam.user.application.provided.command.UserCommand;
import com.sprint.deokhugam.user.application.required.PasswordHasher;
import com.sprint.deokhugam.user.application.required.UserRepositoryPort;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.exception.UserErrorCode;
import com.sprint.deokhugam.user.domain.ranking.Period;
import com.sprint.deokhugam.user.domain.ranking.PeriodStats;
import com.sprint.deokhugam.user.domain.ranking.UserActivityEvent;
import com.sprint.deokhugam.user.domain.ranking.UserActivityMetrics;
import com.sprint.deokhugam.user.domain.ranking.UserRankingStats;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@RequiredArgsConstructor
public class UserCommandService implements UserCommand, UserActivityCommand {

  private final UserRepositoryPort userRepositoryPort;
  private final PasswordHasher passwordHasher;

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  @Override
  public UserResult registerUser(RegisterUserCommand request) {
    Email email = Email.to(request.email());

    if (userRepositoryPort.existsByEmail(email)) {
      throw new BusinessException(UserErrorCode.DUPLICATE_EMAIL);
    }

    String encode = passwordHasher.hash(request.password());
    Password password = Password.to(encode);
    String nickname = request.nickname();
    User user = User.create(nickname, email, password);
    user.initializeRankingStats(LocalDate.now(SEOUL));
    User saved = userRepositoryPort.save(user);
    return UserResult.from(saved);
  }

  @Override
  public void withdraw(UUID userId, UUID headerId) {
    if (!userId.equals(headerId)) {
      throw new BusinessException(UserErrorCode.FORBIDDEN);
    }
    User user = getUser(userId);

    user.softDelete();
  }

  @Override
  public void delete(UUID userId) {
    userRepositoryPort.remove(userId);
  }

  @Override
  public UserResult update(UUID userId, UUID headerId, String nickname) {
    if (!userId.equals(headerId)) {
      throw new BusinessException(UserErrorCode.FORBIDDEN);
    }
    User user = getUser(userId);
    user.updateNickname(nickname);

    return UserResult.from(user);
  }

  private @NonNull User getUser(UUID userId) {
    User user =
        userRepositoryPort
            .findById(userId)
            .filter(find -> !find.isDeleted())
            .orElseThrow(() -> new BusinessException(UserErrorCode.NOT_FOUND));
    return user;
  }

  @Override
  public void apply(UserActivityEvent event) {
    if (event == null) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT);
    }

    LocalDate occurredOn = event.occurredAt().atZone(SEOUL).toLocalDate();
    boolean author =
        switch (event.role()) {
          case UserActivityEvent.AUTHOR -> true;
          case UserActivityEvent.ACTOR -> false;
          case null, default -> throw new IllegalArgumentException("알 수 없는 활동 역할: " + event.role());
        };

    // 마감과 활동 누적이 같은 통계를 덮어쓰지 않도록 대상을 잠그고 조회한다
    User user = userRepositoryPort.findByIdForUpdate(event.targetUserId()).orElse(null);
    if (user == null || user.isDeleted()) {
      return;
    }

    UserRankingStats stats = user.getRankingStats();

    if (stats == null) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT);
    }

    // 자정 직후 마감 전에 어제 이벤트가 도착해도 버리지 않는다. 미래 날짜만 막는다
    if (occurredOn.isAfter(stats.current().daily().date())) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT);
    }

    // 작성자 지표는 리뷰를 쓴 날이 속한 기간에만 더한다
    LocalDate reviewCreatedOn = author ? event.reviewCreatedAt().atZone(SEOUL).toLocalDate() : null;

    PeriodStats current = stats.current();
    PeriodStats updatedCurrent = current;

    for (Period period :
        List.of(current.daily(), current.weekly(), current.monthly(), current.allTime())) {
      if (period.covers(occurredOn) && (!author || period.covers(reviewCreatedOn))) {
        updatedCurrent =
            updatedCurrent.withPeriod(
                period.withMetrics(applyAction(period.metrics(), event.action(), author)));
      }
    }

    user.updateRankingStats(
        new UserRankingStats(updatedCurrent, stats.published(), stats.lastPublished()));
  }

  private UserActivityMetrics applyAction(
      UserActivityMetrics metrics, String action, boolean author) {
    return switch (action) {
      case UserActivityEvent.LIKE_ADDED ->
          author ? metrics.changeReviewLikeCount(1) : metrics.changeParticipatedLikeCount(1);
      case UserActivityEvent.LIKE_REMOVED ->
          author ? metrics.changeReviewLikeCount(-1) : metrics.changeParticipatedLikeCount(-1);
      case UserActivityEvent.COMMENT_ADDED ->
          author ? metrics.changeReviewCommentCount(1) : metrics.changeParticipatedCommentCount(1);
      default -> throw new BusinessException(CommonErrorCode.INVALID_INPUT);
    };
  }

  @Override
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void closeRanking(UUID userId, LocalDate date) {
    userRepositoryPort.lockRankingUsers(userId, userId);
    User user =
        userRepositoryPort
            .findById(userId)
            .orElseThrow(() -> new IllegalStateException("마감 대상 유저가 없습니다: " + userId));

    UserRankingStats stats = user.getRankingStats();

    if (stats == null) {
      throw new IllegalStateException("유저 순위 통계 초기화가 필요합니다: " + userId);
    }

    user.updateRankingStats(stats.close(date));
  }
}
