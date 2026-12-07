package com.sprint.deokhugam.user.adapter.persistence;

import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.User;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface UserJpaRepository extends JpaRepository<User, UUID> {

  @Query(
      """
      select u.id
      from User u
      where u.rankingStats is not null
      order by u.id
      """)
  List<UUID> findRankingTargetIds();

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select u from User u where u.id in (:actorId, :authorId) order by u.id")
  List<User> lockRankingUsers(UUID actorId, UUID authorId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select u from User u where u.id = :id")
  Optional<User> findByIdForUpdate(UUID id);

  boolean existsByEmail(Email email);

  Optional<User> findByEmail(Email email);
}
