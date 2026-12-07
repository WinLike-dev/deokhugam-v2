package com.sprint.deokhugam.common.cache;

import java.util.Locale;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public enum CacheRegion {
  POPULAR_BOOKS("cache:popular-books:"),
  POPULAR_REVIEWS("cache:popular-reviews:"),
  POWER_USERS("cache:power-users:"),
  BOOK_DETAIL("cache:book:detail:");

  private final String prefix;

  String key(String suffix) {
    return prefix + suffix;
  }

  String tag() {
    return name().toLowerCase(Locale.ROOT);
  }
}
