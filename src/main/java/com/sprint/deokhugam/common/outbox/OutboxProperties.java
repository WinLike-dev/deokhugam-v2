package com.sprint.deokhugam.common.outbox;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.outbox")
public record OutboxProperties(
    boolean enabled,
    @NotNull @DurationMin(millis = 1) Duration pollInterval,
    @Positive int batchSize,
    @Positive int maxAttempts,
    @NotNull @DurationMin(millis = 1) Duration retention) {}
