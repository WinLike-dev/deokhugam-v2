package com.sprint.deokhugam.notification.adapter.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.sprint.deokhugam.common.batch.MaintenanceBatchRunner;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NotificationSchedulerTest {

  @Test
  void 현재_회차를_정각으로_고정해_정리_잡을_실행한다() {
    MaintenanceBatchRunner runner = mock(MaintenanceBatchRunner.class);
    Instant before = Instant.now().truncatedTo(ChronoUnit.HOURS);
    new NotificationScheduler(runner).scheduledDelete();
    Instant after = Instant.now().truncatedTo(ChronoUnit.HOURS);

    ArgumentCaptor<Instant> scheduledAt = ArgumentCaptor.forClass(Instant.class);
    verify(runner).cleanupScheduled(eq("notificationCleanupJob"), scheduledAt.capture());
    assertThat(scheduledAt.getValue()).isBetween(before, after);
  }
}
