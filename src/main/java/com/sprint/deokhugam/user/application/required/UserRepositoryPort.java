package com.sprint.deokhugam.user.application.required;

import com.sprint.deokhugam.user.application.dto.PowerUserCursor;
import com.sprint.deokhugam.user.application.dto.query.PowerUserSearchCond;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.User;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepositoryPort {

  User save(User user);

  boolean existsByEmail(Email email);

  Optional<User> findByEmail(Email email);

  Optional<User> findById(UUID userId);

  // 점수 반영은 대상 User를 잠그고 조회해 배치 마감·리밸런싱과 경합해도 덮어쓰지 않게 한다
  Optional<User> findByIdForUpdate(UUID userId);

  void lockRankingUsers(UUID actorId, UUID authorId);

  List<UUID> findCleanupIds(Instant cutoff, int limit);

  void remove(UUID userId);

  List<UUID> findRankingTargetIds();

  List<User> findPowerUsers(PowerUserSearchCond condition, LocalDate publishedOn);

  long countPowerUsers(LocalDate publishedOn);

  long countPowerUsersAhead(PowerUserCursor point, Instant createdAt);
}
