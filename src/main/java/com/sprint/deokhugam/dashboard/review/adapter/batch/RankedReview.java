package com.sprint.deokhugam.dashboard.review.adapter.batch;

import java.util.UUID;

// 집계 쿼리가 순위까지 매겨 넘기는 행
public record RankedReview(UUID reviewId, long likeCount, long commentCount, long rank) {}
