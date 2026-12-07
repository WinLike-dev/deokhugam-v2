package com.sprint.deokhugam.user.application;

import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.cache.CacheTransactions;
import com.sprint.deokhugam.common.cache.RedisLookAsideCache;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.user.application.dto.PowerUserCursor;
import com.sprint.deokhugam.user.application.dto.query.LoginUserQuery;
import com.sprint.deokhugam.user.application.dto.query.PowerUserSearchCond;
import com.sprint.deokhugam.user.application.dto.result.PowerUserResult;
import com.sprint.deokhugam.user.application.dto.result.UserResult;
import com.sprint.deokhugam.user.application.provided.query.UserFinder;
import com.sprint.deokhugam.user.application.provided.query.UserLogin;
import com.sprint.deokhugam.user.application.required.PasswordHasher;
import com.sprint.deokhugam.user.application.required.UserRepositoryPort;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.exception.UserErrorCode;
import com.sprint.deokhugam.user.domain.ranking.Period;
import com.sprint.deokhugam.user.domain.ranking.PeriodStats;
import com.sprint.deokhugam.user.domain.ranking.RankingPeriod;
import com.sprint.deokhugam.user.domain.ranking.UserActivityMetrics;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

@Service
@RequiredArgsConstructor
public class UserQueryService implements UserFinder, UserLogin {

  private static final TypeReference<CursorPageResponse<PowerUserResult>> PAGE =
      new TypeReference<>() {};

  private final UserRepositoryPort userRepositoryPort;
  private final PasswordHasher passwordHasher;
  private final RedisLookAsideCache cache;
  private final CacheTransactions cacheTransactions;

  @Override
  @Transactional(readOnly = true)
  public User findByIdOrThrow(UUID userId) {
    return userRepositoryPort
        .findById(userId)
        .filter(user -> !user.isDeleted())
        .orElseThrow(() -> new BusinessException(UserErrorCode.NOT_FOUND));
  }

  @Override
  @Transactional(readOnly = true)
  public UserResult getUserDetail(UUID userId) {
    User user = findByIdOrThrow(userId);
    return UserResult.from(user);
  }

  @Override
  @Transactional(readOnly = true)
  public UserResult login(LoginUserQuery query) {
    Email email = Email.to(query.email());
    User user = findByEmail(email);
    if (user.getPassword() == null) {
      throw new BusinessException(AuthErrorCode.SOCIAL_ACCOUNT_ONLY);
    }
    boolean matches = passwordHasher.matches(query.password(), user.getPassword().password());
    if (!matches) {
      throw new BusinessException(UserErrorCode.LOGIN_FAILED);
    }
    return UserResult.from(user);
  }

  @Override
  @Transactional(readOnly = true)
  public List<UUID> findCleanupIds(Instant cutoff, int limit) {
    return userRepositoryPort.findCleanupIds(cutoff, limit);
  }

  @Override
  @Transactional(readOnly = true)
  public List<UUID> findRankingTargetIds() {
    return userRepositoryPort.findRankingTargetIds();
  }

  @Override
  public CursorPageResponse<PowerUserResult> findPowerUsers(PowerUserSearchCond cond) {
    LocalDate publishedOn = LocalDate.now(ZoneId.of("Asia/Seoul"));
    return cache.get(
        CacheRegion.POWER_USERS,
        publishedOn + ":" + cond.period() + ":" + cond.direction() + ":" + cond.limit(),
        cond.cursor() == null && cond.after() == null,
        PAGE,
        () -> cacheTransactions.readSnapshot(() -> loadPowerUsers(cond, publishedOn)));
  }

  private CursorPageResponse<PowerUserResult> loadPowerUsers(
      PowerUserSearchCond cond, LocalDate publishedOn) {
    List<User> rows = userRepositoryPort.findPowerUsers(cond, publishedOn);
    long totalElements = userRepositoryPort.countPowerUsers(publishedOn);
    CursorPageResponse<User> pageResponse =
        CursorPageResponse.of(
            rows,
            cond.limit(),
            user -> cursorOf(user, cond.period(), publishedOn).encode(),
            User::getCreatedAt,
            totalElements);
    if (pageResponse.content().isEmpty()) {
      return new CursorPageResponse<>(List.of(), null, null, 0, totalElements, false);
    }

    User first = pageResponse.content().getFirst();
    long firstRank =
        userRepositoryPort.countPowerUsersAhead(
                cursorOf(first, cond.period(), publishedOn), first.getCreatedAt())
            + 1;

    List<PowerUserResult> content = new ArrayList<>(pageResponse.size());

    for (int i = 0; i < pageResponse.size(); i++) {
      long rank = cond.direction() == Direction.ASC ? firstRank + i : firstRank - i;
      content.add(toPowerUserResult(pageResponse.content().get(i), cond.period(), rank));
    }
    return new CursorPageResponse<>(
        content,
        pageResponse.nextCursor(),
        pageResponse.nextAfter(),
        pageResponse.size(),
        pageResponse.totalElements(),
        pageResponse.hasNext());
  }

  private PowerUserCursor cursorOf(User user, RankingPeriod period, LocalDate publishedOn) {
    return new PowerUserCursor(period, publishedOn, scoreUnits(user, period), user.getId());
  }

  private PowerUserResult toPowerUserResult(User user, RankingPeriod period, long rank) {
    PeriodStats published = user.getRankingStats().published();

    Period selected =
        switch (period) {
          case DAILY -> published.daily();
          case WEEKLY -> published.weekly();
          case MONTHLY -> published.monthly();
          case ALL_TIME -> published.allTime();
        };

    UserActivityMetrics metrics = selected.metrics();

    double reviewScoreSum =
        (metrics.reviewLikeCount() * 3L + metrics.reviewCommentCount() * 7L) / 10.0;

    return new PowerUserResult(
        user.getId(),
        user.getNickname(),
        period,
        user.getCreatedAt(),
        rank,
        scoreUnits(user, period) / 100.0,
        reviewScoreSum,
        metrics.participatedLikeCount(),
        metrics.participatedCommentCount());
  }

  private long scoreUnits(User user, RankingPeriod period) {
    return switch (period) {
      case DAILY -> user.getDailyScore();
      case WEEKLY -> user.getWeeklyScore();
      case MONTHLY -> user.getMonthlyScore();
      case ALL_TIME -> user.getAllTimeScore();
    };
  }

  private User findByEmail(Email email) {
    return userRepositoryPort
        .findByEmail(email)
        .filter(user -> !user.isDeleted())
        .orElseThrow(() -> new BusinessException(UserErrorCode.LOGIN_FAILED));
  }
}
