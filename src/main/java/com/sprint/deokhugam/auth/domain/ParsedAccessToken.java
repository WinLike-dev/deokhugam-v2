package com.sprint.deokhugam.auth.domain;

import java.time.Instant;

public record ParsedAccessToken(
    AuthPrincipal principal, String jti, Instant issuedAt, Instant expiresAt) {}
