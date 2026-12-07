package com.sprint.deokhugam.common.batch;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.JobRestartException;
import org.springframework.stereotype.Component;

// 순위 배치는 (period, baseDate, runId)로 실행한다. 같은 runId로 다시 부르면 실패한 실행만 재시작된다
@Slf4j
@Component
@RequiredArgsConstructor
public class RankingBatchRunner {

  public static final String POPULAR_BOOK_JOB = "popularBookRankingJob";
  public static final String POPULAR_REVIEW_JOB = "popularReviewRankingJob";
  private static final Set<String> RANKING_JOBS = Set.of(POPULAR_BOOK_JOB, POPULAR_REVIEW_JOB);

  private final JobOperator jobOperator;
  private final Map<String, Job> jobs;
  private final BatchScheduleLock lock;
  private final BatchJobProperties properties;

  // 한 기간이 실패해도 나머지 기간은 실행한다
  public List<BatchRunResult> runScheduled(String jobName, LocalDate baseDate) {
    List<BatchRunResult> results = new ArrayList<>();
    long runId = System.currentTimeMillis();
    lock.tryRun(
        jobName,
        properties.scheduleLockAtLeast(),
        () -> {
          for (RankingPeriod period : RankingPeriod.values()) {
            try {
              results.add(start(jobName, period, baseDate, runId));
            } catch (RuntimeException e) {
              log.error("배치 실행 실패. job={}, period={}, baseDate={}", jobName, period, baseDate, e);
            }
          }
        });
    return results;
  }

  public List<BatchRunResult> runManually(
      String jobName, RankingPeriod period, LocalDate baseDate, Long runId) {
    if (!RANKING_JOBS.contains(jobName)) {
      throw new BusinessException(CommonErrorCode.NOT_FOUND, "실행할 수 없는 배치입니다. job=" + jobName);
    }
    List<RankingPeriod> periods =
        period == null ? List.of(RankingPeriod.values()) : List.of(period);
    LocalDate date = baseDate == null ? LocalDate.now(RankingPeriod.ZONE) : baseDate;
    long id = runId == null ? System.currentTimeMillis() : runId;

    List<BatchRunResult> results = new ArrayList<>();
    boolean ran =
        lock.tryRun(
            jobName,
            Duration.ZERO,
            () -> periods.forEach(p -> results.add(start(jobName, p, date, id))));
    if (!ran) {
      throw new BusinessException(CommonErrorCode.CONFLICT, "같은 배치가 실행 중입니다. job=" + jobName);
    }
    return results;
  }

  private BatchRunResult start(
      String jobName, RankingPeriod period, LocalDate baseDate, long runId) {
    JobParameters parameters =
        new JobParametersBuilder()
            .addString("period", period.name())
            .addLocalDate("baseDate", baseDate)
            .addLong("runId", runId)
            .toJobParameters();
    try {
      return BatchRunResult.of(
          jobOperator.start(jobs.get(jobName), parameters), period, baseDate, runId, null);
    } catch (JobInstanceAlreadyCompleteException e) {
      throw new BusinessException(
          CommonErrorCode.CONFLICT, "이미 완료된 실행입니다. 새 runId로 실행하세요. runId=" + runId, e);
    } catch (JobExecutionAlreadyRunningException | JobRestartException e) {
      throw new BusinessException(CommonErrorCode.CONFLICT, e.getMessage(), e);
    } catch (InvalidJobParametersException e) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT, e.getMessage(), e);
    }
  }
}
