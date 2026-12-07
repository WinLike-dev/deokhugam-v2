package com.sprint.deokhugam.common.batch;

import com.sprint.deokhugam.common.ranking.RankingPeriod;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// period를 비우면 네 기간을 모두, baseDate를 비우면 오늘(서울) 기준으로 실행한다
@RestController
@RequestMapping("/api/admin/batches")
@RequiredArgsConstructor
public class AdminBatchController {

  private final RankingBatchRunner runner;

  @PostMapping("/{jobName}/run")
  public ResponseEntity<List<BatchRunResult>> run(
      @PathVariable String jobName,
      @RequestParam(required = false) RankingPeriod period,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate baseDate,
      @RequestParam(required = false) Long runId) {
    return ResponseEntity.ok(runner.runManually(jobName, period, baseDate, runId));
  }
}
