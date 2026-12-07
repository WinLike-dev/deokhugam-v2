package com.sprint.deokhugam.dashboard.book.adapter.scheduler;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.RankingBatchRunner;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.dashboard.book.application.PopularBookRankingUseCase;
import java.time.Duration;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class PopularBookRankingSchedulerTest {

  private final RankingBatchRunner batchRunner = mock(RankingBatchRunner.class);
  private final PopularBookRankingUseCase legacyRanking = mock(PopularBookRankingUseCase.class);

  private PopularBookRankingScheduler scheduler(boolean v2Enabled) {
    return new PopularBookRankingScheduler(
        batchRunner,
        legacyRanking,
        new BatchJobProperties(
            v2Enabled, 500, 50, 3, 10, Duration.ofMinutes(10), Duration.ofSeconds(30)));
  }

  @Test
  void v2_배치가_켜져_있으면_Spring_Batch_잡으로_실행한다() {
    scheduler(true).calculateRanking();

    verify(batchRunner).runScheduled(eq(RankingBatchRunner.POPULAR_BOOK_JOB), any(LocalDate.class));
    verifyNoInteractions(legacyRanking);
  }

  @Test
  void v2_배치를_끄면_한_기간이_실패해도_v1_방식으로_모든_기간을_집계한다() {
    willThrow(new RuntimeException("집계 실패"))
        .given(legacyRanking)
        .calculateRankings(eq(RankingPeriod.DAILY), any(LocalDate.class));

    scheduler(false).calculateRanking();

    for (RankingPeriod period : RankingPeriod.values()) {
      verify(legacyRanking).calculateRankings(eq(period), any(LocalDate.class));
    }
    verifyNoInteractions(batchRunner);
  }
}
