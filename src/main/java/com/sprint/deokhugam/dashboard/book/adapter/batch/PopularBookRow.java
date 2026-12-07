package com.sprint.deokhugam.dashboard.book.adapter.batch;

import java.util.UUID;

public record PopularBookRow(
    UUID bookId, long reviewCount, double averageRating, double score, long rank) {}
