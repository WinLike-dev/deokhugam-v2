package com.sprint.deokhugam.common.cache;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.cache")
public record CacheProperties(
    boolean enabled,
    boolean stampedeProtection,
    Duration popularBooks,
    Duration popularReviews,
    Duration powerUsers,
    Duration bookDetail,
    double jitterRatio,
    Duration lockLease,
    Duration lockWait,
    Duration lockPollInterval) {

  Duration ttl(CacheRegion region) {
    return switch (region) {
      case POPULAR_BOOKS -> popularBooks;
      case POPULAR_REVIEWS -> popularReviews;
      case POWER_USERS -> powerUsers;
      case BOOK_DETAIL -> bookDetail;
    };
  }
}
