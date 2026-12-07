package com.sprint.deokhugam.user.adapter.scheduler;

import com.sprint.deokhugam.common.batch.MaintenanceBatchRunner;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class UserCleanupScheduler {

  private final MaintenanceBatchRunner batchRunner;

  @Scheduled(cron = "0 0 0 * * *", zone = "Asia/Seoul")
  public void cleanup() {
    batchRunner.cleanupScheduled(
        MaintenanceBatchRunner.ACCOUNT_PURGE_JOB,
        LocalDate.now(RankingPeriod.ZONE).atStartOfDay(RankingPeriod.ZONE).toInstant());
  }
}
