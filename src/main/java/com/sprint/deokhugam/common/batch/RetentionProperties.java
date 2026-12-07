package com.sprint.deokhugam.common.batch;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.retention")
public record RetentionProperties(Duration withdrawnUser, Duration confirmedNotification) {}
