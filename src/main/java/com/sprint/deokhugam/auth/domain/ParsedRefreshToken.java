package com.sprint.deokhugam.auth.domain;

import java.time.Instant;

public record ParsedRefreshToken(
    AuthPrincipal principal, String jti, String familyId, Instant expiresAt) {}
