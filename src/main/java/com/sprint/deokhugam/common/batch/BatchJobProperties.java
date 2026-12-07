package com.sprint.deokhugam.common.batch;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.batch")
public record BatchJobProperties(
    boolean v2Enabled,
    int chunkSize,
    int purgeChunkSize,
    int retryLimit,
    int skipLimit,
    Duration scheduleLockLease,
    Duration scheduleLockAtLeast) {}
