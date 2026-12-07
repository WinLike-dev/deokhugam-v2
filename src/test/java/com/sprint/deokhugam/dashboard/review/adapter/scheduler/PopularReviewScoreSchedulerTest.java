package com.sprint.deokhugam.dashboard.review.adapter.scheduler;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.RankingBatchRunner;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.dashboard.review.application.provided.PopularReviewUseCase;
import java.time.Duration;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class PopularReviewScoreSchedulerTest {

  private final RankingBatchRunner batchRunner = mock(RankingBatchRunner.class);
  private final PopularReviewUseCase popularReviewUseCase = mock(PopularReviewUseCase.class);

  private PopularReviewScoreScheduler scheduler(boolean v2Enabled) {
    return new PopularReviewScoreScheduler(
        batchRunner,
        popularReviewUseCase,
        new BatchJobProperties(
            v2Enabled, 500, 50, 3, 10, Duration.ofMinutes(10), Duration.ofSeconds(30)));
  }

  @Test
  @DisplayName("v2 배치가 켜져 있으면 락을 거쳐 Spring Batch 잡으로 실행한다")
  void calculatePopularReviews_batchJob() {
    // When
    scheduler(true).calculatePopularReviews();

    // Then
    verify(batchRunner)
        .runScheduled(eq(RankingBatchRunner.POPULAR_REVIEW_JOB), any(LocalDate.class));
    verifyNoInteractions(popularReviewUseCase);
  }

  @Test
  @DisplayName("v2 배치를 끄면 모든 기간을 v1.0 방식으로 각각 집계한다")
  void calculatePopularReviews_legacyAllPeriods() {
    // When
    scheduler(false).calculatePopularReviews();

    // Then
    for (RankingPeriod period : RankingPeriod.values()) {
      verify(popularReviewUseCase).aggregatePopularReviews(eq(period), any(LocalDate.class));
    }
    verifyNoInteractions(batchRunner);
  }

  @Test
  @DisplayName("v1.0 방식에서 한 기간이 실패해도 나머지 기간은 계속 집계한다")
  void calculatePopularReviews_continueAfterFailure() {
    // Given
    willThrow(new RuntimeException("집계 실패"))
        .given(popularReviewUseCase)
        .aggregatePopularReviews(eq(RankingPeriod.DAILY), any(LocalDate.class));

    // When
    scheduler(false).calculatePopularReviews();

    // Then
    for (RankingPeriod period : RankingPeriod.values()) {
      verify(popularReviewUseCase).aggregatePopularReviews(eq(period), any(LocalDate.class));
    }
  }
}
