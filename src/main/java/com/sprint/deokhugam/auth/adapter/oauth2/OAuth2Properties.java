package com.sprint.deokhugam.auth.adapter.oauth2;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.oauth2")
public record OAuth2Properties(
    Duration codeTtl,
    URI redirectUri,
    URI failureRedirectUri,
    String googleClientId,
    String googleClientSecret,
    String kakaoClientId,
    String kakaoClientSecret) {}
