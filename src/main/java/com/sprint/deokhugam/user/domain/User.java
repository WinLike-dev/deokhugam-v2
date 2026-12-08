package com.sprint.deokhugam.user.domain;

import com.sprint.deokhugam.common.entity.BaseSoftDeletableEntity;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.user.domain.exception.UserErrorCode;
import com.sprint.deokhugam.user.domain.ranking.PeriodStats;
import com.sprint.deokhugam.user.domain.ranking.UserRankingStats;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.DynamicUpdate;

@Entity
@Getter
@DynamicUpdate
@Table(name = "users")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User extends BaseSoftDeletableEntity {

  @Column(name = "name", nullable = false, length = 20)
  private String nickname;

  @Column(name = "email", nullable = false, unique = true)
  private Email email;

  @Column(name = "password")
  private Password password;

  @Enumerated(EnumType.STRING)
  @Column(name = "role", nullable = false, length = 20)
  private Role role = Role.USER;

  @Column(name = "ranking_stats", columnDefinition = "text")
  private UserRankingStats rankingStats;

  @ColumnDefault("0")
  @Column(name = "daily_score", nullable = false)
  private long dailyScore;

  @ColumnDefault("0")
  @Column(name = "weekly_score", nullable = false)
  private long weeklyScore;

  @ColumnDefault("0")
  @Column(name = "monthly_score", nullable = false)
  private long monthlyScore;

  @ColumnDefault("0")
  @Column(name = "all_time_score", nullable = false)
  private long allTimeScore;

  @Column(name = "ranking_published_on")
  private LocalDate rankingPublishedOn;

  private User(String nickname, Email email, Password password, Role role) {
    this.nickname = nickname;
    this.email = email;
    this.password = password;
    this.role = role;
  }

  public boolean hasLocalPassword() {
    return password != null;
  }

  public void updateNickname(String nickname) {
    if (this.nickname.equals(nickname)) {
      throw new BusinessException(UserErrorCode.DUPLICATE_NICKNAME);
    }
    this.nickname = nickname;
  }

  public void updateRankingStats(UserRankingStats updatedStats) {
    if (updatedStats == null) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT);
    }
    this.rankingStats = updatedStats;
    this.rankingPublishedOn = updatedStats.lastPublished();

    PeriodStats published = updatedStats.published();

    this.dailyScore = published.daily().scoreUnits();
    this.weeklyScore = published.weekly().scoreUnits();
    this.monthlyScore = published.monthly().scoreUnits();
    this.allTimeScore = published.allTime().scoreUnits();
  }

  public void initializeRankingStats(LocalDate date) {
    if (this.rankingStats != null) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT);
    }

    updateRankingStats(UserRankingStats.empty(date));
  }

  public static User create(String nickname, Email email, Password password) {
    return new User(nickname, email, password, Role.USER);
  }

  public static User createSocial(String nickname, Email email) {
    String name = nickname == null || nickname.isBlank() ? "덕후" : nickname.strip();
    if (name.length() > 20) {
      int end = Character.isHighSurrogate(name.charAt(19)) ? 19 : 20;
      name = name.substring(0, end).stripTrailing();
    }
    return new User(name, email, null, Role.USER);
  }

  public static User createAdmin(String nickname, Email email, Password password) {
    return new User(nickname, email, password, Role.ADMIN);
  }
}
