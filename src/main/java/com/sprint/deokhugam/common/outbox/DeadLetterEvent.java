package com.sprint.deokhugam.common.outbox;

import java.time.OffsetDateTime;
import java.util.UUID;

public record DeadLetterEvent(
    UUID id,
    UUID eventId,
    String consumerGroup,
    String originalTopic,
    String dltTopic,
    String partitionKey,
    String eventType,
    String payload,
    String errorMessage,
    String status,
    OffsetDateTime failedAt,
    OffsetDateTime replayedAt) {}
