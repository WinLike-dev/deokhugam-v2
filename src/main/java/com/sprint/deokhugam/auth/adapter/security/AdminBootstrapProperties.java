package com.sprint.deokhugam.auth.adapter.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.security.bootstrap-admin")
public record AdminBootstrapProperties(
    boolean enabled, String email, String nickname, String password) {}
