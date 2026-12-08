package com.sprint.deokhugam.common.batch;

import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.common.search.SearchReindexBatchRunner;
import java.time.Instant;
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

@RestController
@RequestMapping("/api/admin/batches")
@RequiredArgsConstructor
public class AdminBatchController {

  private final RankingBatchRunner runner;
  private final MaintenanceBatchRunner maintenanceRunner;
  private final SearchReindexBatchRunner searchReindexRunner;

  @PostMapping("/{jobName}/run")
  public ResponseEntity<List<BatchRunResult>> run(
      @PathVariable String jobName,
      @RequestParam(required = false) RankingPeriod period,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate baseDate,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate targetDate,
      @RequestParam(required = false) Instant cutoff,
      @RequestParam(required = false) Long runId) {
    if (searchReindexRunner.supports(jobName)) {
      return ResponseEntity.ok(List.of(searchReindexRunner.runManually(jobName, runId)));
    }
    if (maintenanceRunner.supports(jobName)) {
      return ResponseEntity.ok(
          List.of(
              maintenanceRunner.runManually(
                  jobName, targetDate == null ? baseDate : targetDate, cutoff, runId)));
    }
    return ResponseEntity.ok(runner.runManually(jobName, period, baseDate, runId));
  }
}
