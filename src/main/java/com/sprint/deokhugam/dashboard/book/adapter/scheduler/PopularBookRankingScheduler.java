package com.sprint.deokhugam.dashboard.book.adapter.scheduler;

import com.sprint.deokhugam.common.batch.BatchJobProperties;
import com.sprint.deokhugam.common.batch.BatchRunResult;
import com.sprint.deokhugam.common.batch.RankingBatchRunner;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.dashboard.book.application.PopularBookRankingUseCase;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@RequiredArgsConstructor
@Component
public class PopularBookRankingScheduler {
  private final RankingBatchRunner batchRunner;
  private final PopularBookRankingUseCase legacyRanking;
  private final BatchJobProperties properties;

  /*
   도서 레코드 수 * 4 만큼 레코드 생성 문제 인지 -> 제한 으로 문제 해결하기로 결정

   추가 문제 가능성
   1. 도서의 레코드 수가 많을 경우(스프링 컨테이너의 메모리 문제) -> 쿼리레벨 계산을 고려하던지 전체 집계를 원한다면 청크로 쪼개서 가져오고 뒤 개선안을 생각
   2. 유스케이스가 변하거나 전체 조회가 필요할 경우 -> 전체 집계 결과를 별도 테이블로 제공하고 보관 기간을 정해 레코드수를 관리한다

   이전 문제 및 장점
   - 문제 : 도서의 레코드 수가 많다면 저장할 레코드수가 O(n) 만큼 늘어난다
   - 장점 : 모든 이력을 하나의 테이블로 관리할 수 있다

   변환 문제 및 장점
   - 문제 : 20위 밖의 데이터는 저장안함.
   - 장점 : 이전 문제에서 레코드수 문제를 해결
  */
  @Scheduled(cron = "0 0 0 * * *", zone = "Asia/Seoul")
  public void calculateRanking() {
    LocalDate baseDate = LocalDate.now(RankingPeriod.ZONE);

    if (properties.v2Enabled()) {
      for (BatchRunResult result :
          batchRunner.runScheduled(RankingBatchRunner.POPULAR_BOOK_JOB, baseDate)) {
        log.info(
            "인기도서 집계 --- period = {}, baseDate = {}, status = {}",
            result.period(),
            baseDate,
            result.status());
      }
      return;
    }

    // app.batch.v2-enabled=false: v1.0 방식으로 되돌린다
    for (RankingPeriod period : RankingPeriod.values()) {
      try {
        legacyRanking.calculateRankings(period, baseDate);
      } catch (Exception e) {
        log.error("랭킹 배치작업 실패 --- period = {}, baseDate = {}", period, baseDate, e);
      }
    }
  }
}
