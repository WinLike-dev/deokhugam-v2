package com.sprint.deokhugam.dashboard.review.adapter.scheduler;

import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.BatchRunResult;
import com.sprint.deokhugam.common.batch.RankingBatchRunner;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.dashboard.review.application.provided.PopularReviewUseCase;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class PopularReviewScoreScheduler {

  private final RankingBatchRunner batchRunner;
  private final PopularReviewUseCase popularReviewUseCase;
  private final BatchJobProperties properties;

  // 매일 0시 0분 0초에 실행
  @Scheduled(cron = "0 0 0 * * *", zone = "Asia/Seoul")
  public void calculatePopularReviews() {
    LocalDate baseDate = LocalDate.now(RankingPeriod.ZONE);

    if (properties.v2Enabled()) {
      for (BatchRunResult result :
          batchRunner.runScheduled(RankingBatchRunner.POPULAR_REVIEW_JOB, baseDate)) {
        log.info(
            "인기 리뷰 집계 --- period = {}, baseDate = {}, status = {}",
            result.period(),
            baseDate,
            result.status());
      }
      return;
    }

    // app.batch.v2-enabled=false: v1.0 방식으로 되돌린다. 기간마다 트랜잭션이 나뉘어 한 기간이 실패해도 나머지는 저장
    for (RankingPeriod period : RankingPeriod.values()) {
      try {
        popularReviewUseCase.aggregatePopularReviews(period, baseDate);
      } catch (Exception e) {
        log.error("인기 리뷰 집계 실패 --- period = {}, baseDate = {}", period, baseDate, e);
      }
    }
  }
}
