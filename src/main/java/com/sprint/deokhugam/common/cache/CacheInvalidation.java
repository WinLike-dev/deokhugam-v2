package com.sprint.deokhugam.common.cache;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class CacheInvalidation {

  private final RedisLookAsideCache cache;
  private final CacheTransactions transactions;

  public void evict(CacheRegion region, String suffix) {
    CacheTransactions.afterCommit(() -> cache.evict(region, suffix));
  }

  public void evictAll(CacheRegion region) {
    CacheTransactions.afterCommit(() -> cache.evictMatching(region, ""));
  }

  public void refresh(CacheRegion region, String prefix, Runnable warm) {
    if (!cache.enabled()) {
      return;
    }
    CacheTransactions.afterCommit(
        () -> {
          cache.evictMatching(region, prefix);
          try {
            transactions.outsideTransaction(warm);
          } catch (RuntimeException e) {
            log.warn("캐시 워밍 실패. cache={}", region.tag(), e);
          }
        });
  }
}
