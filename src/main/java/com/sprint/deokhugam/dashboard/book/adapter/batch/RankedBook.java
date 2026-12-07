package com.sprint.deokhugam.dashboard.book.adapter.batch;

import java.util.UUID;

// 집계 쿼리가 순위까지 매겨 넘기는 행
public record RankedBook(UUID bookId, long reviewCount, double averageRating, long rank) {}
