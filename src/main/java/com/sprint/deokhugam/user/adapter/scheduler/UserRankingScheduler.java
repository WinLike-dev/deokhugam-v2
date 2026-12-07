package com.sprint.deokhugam.user.adapter.scheduler;

import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.MaintenanceBatchRunner;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.user.application.PowerUserCacheRefresh;
import com.sprint.deokhugam.user.application.provided.command.UserActivityCommand;
import com.sprint.deokhugam.user.application.provided.query.UserFinder;
import java.time.LocalDate;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class UserRankingScheduler {

  private final UserFinder userFinder;
  private final UserActivityCommand userCommand;
  private final PowerUserCacheRefresh cacheRefresh;
  private final MaintenanceBatchRunner batchRunner;
  private final BatchJobProperties properties;

  @Scheduled(cron = "0 0 * * * *", zone = "Asia/Seoul")
  public void closeRanking() {
    LocalDate today = LocalDate.now(RankingPeriod.ZONE);
    if (properties.v2Enabled()) {
      batchRunner.closePowerUsersScheduled(today);
      return;
    }

    for (UUID userId : userFinder.findRankingTargetIds()) {
      try {
        userCommand.closeRanking(userId, today);
      } catch (RuntimeException e) {
        log.error("유저 순위 마감 실패. userId={}, date={}", userId, today, e);
      }
    }
    cacheRefresh.refresh();
  }
}
