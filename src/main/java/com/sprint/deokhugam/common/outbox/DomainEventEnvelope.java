package com.sprint.deokhugam.common.outbox;

import java.time.Instant;
import java.util.UUID;

public record DomainEventEnvelope(
    UUID eventId,
    String eventType,
    Instant occurredAt,
    String aggregateType,
    String aggregateId,
    Object payload) {}
