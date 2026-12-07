package com.sprint.deokhugam.user.application;

import com.sprint.deokhugam.common.cache.CacheInvalidation;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.user.application.dto.query.PowerUserSearchCond;
import com.sprint.deokhugam.user.application.provided.query.UserFinder;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PowerUserCacheRefresh {

  private final CacheInvalidation cacheInvalidation;
  private final UserFinder userFinder;

  public void refresh() {
    cacheInvalidation.refresh(
        CacheRegion.POWER_USERS,
        "",
        () -> {
          for (RankingPeriod period : RankingPeriod.values()) {
            userFinder.findPowerUsers(
                new PowerUserSearchCond(period, Direction.DESC, null, null, 20));
          }
        });
  }
}
