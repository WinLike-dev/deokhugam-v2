package com.sprint.deokhugam.user.application.provided.command;

import com.sprint.deokhugam.user.domain.ranking.UserActivityEvent;
import java.time.LocalDate;
import java.util.UUID;

public interface UserActivityCommand {

  void apply(UserActivityEvent event);

  void closeRanking(UUID userId, LocalDate date);
}
