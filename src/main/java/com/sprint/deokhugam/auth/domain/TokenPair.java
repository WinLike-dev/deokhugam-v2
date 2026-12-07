package com.sprint.deokhugam.auth.domain;

public record TokenPair(
    String accessToken,
    String refreshToken,
    String refreshJti,
    String familyId,
    long accessExpiresInSeconds,
    long refreshExpiresInSeconds) {}
