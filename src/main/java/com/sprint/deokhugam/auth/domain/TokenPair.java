package com.sprint.deokhugam.auth.domain;

public record TokenPair(
    String accessToken,
    String refreshToken,
    long accessExpiresInSeconds,
    long refreshExpiresInSeconds) {}
