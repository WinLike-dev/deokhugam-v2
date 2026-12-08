package com.sprint.deokhugam.common.outbox;

import jakarta.validation.constraints.Positive;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// /api/admin/**는 SecurityConfig가 ROLE_ADMIN으로 막는다
@RestController
@RequestMapping("/api/admin/dlq")
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
public class AdminDlqController {

  private final DeadLetterAdminService service;
  private final OutboxAdminService outboxAdminService;

  @GetMapping
  public ResponseEntity<List<DeadLetterEvent>> list(
      @RequestParam(defaultValue = DeadLetterAdminService.STATUS_FAILED) String status,
      @RequestParam(defaultValue = "50") @Positive int limit) {
    return ResponseEntity.ok(service.list(status, limit));
  }

  @PostMapping("/{id}/replay")
  public ResponseEntity<DeadLetterEvent> replay(@PathVariable UUID id) {
    return ResponseEntity.ok(service.replay(id));
  }

  @PostMapping("/outbox/replay")
  public ResponseEntity<Integer> replayFailedOutbox() {
    return ResponseEntity.ok(outboxAdminService.replayFailed());
  }

  @PostMapping("/outbox/{id}/replay")
  public ResponseEntity<Integer> replayFailedOutbox(@PathVariable UUID id) {
    return ResponseEntity.ok(outboxAdminService.replayFailed(id));
  }
}
