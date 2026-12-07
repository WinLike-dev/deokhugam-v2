package com.sprint.deokhugam.dashboard.review.adapter.batch;

import java.util.UUID;

public record PopularReviewRow(
    UUID reviewId, long likeCount, long commentCount, double score, long rank) {}
