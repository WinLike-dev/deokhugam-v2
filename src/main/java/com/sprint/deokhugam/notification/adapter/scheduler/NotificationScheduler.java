package com.sprint.deokhugam.notification.adapter.scheduler;

import com.sprint.deokhugam.common.batch.MaintenanceBatchRunner;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class NotificationScheduler {

  private final MaintenanceBatchRunner batchRunner;

  @Scheduled(cron = "0 0 * * * *", zone = "Asia/Seoul")
  public void scheduledDelete() {
    batchRunner.cleanupScheduled(
        MaintenanceBatchRunner.NOTIFICATION_CLEANUP_JOB,
        Instant.now().truncatedTo(ChronoUnit.HOURS));
  }
}
