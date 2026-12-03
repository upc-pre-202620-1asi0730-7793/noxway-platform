package com.noctiva.noxway.profiles.infrastructure.persistence.jpa.repositories;

import com.noctiva.noxway.profiles.infrastructure.persistence.jpa.entities.AccountPersistenceEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountPersistenceRepository
    extends JpaRepository<AccountPersistenceEntity, UUID> {
  @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
  @org.springframework.data.jpa.repository.Query("select a from AccountPersistenceEntity a where a.id = :id")
  Optional<AccountPersistenceEntity> findByIdForUpdate(@org.springframework.data.repository.query.Param("id") UUID id);

  Optional<AccountPersistenceEntity> findByEmail(String email);

  boolean existsByEmail(String email);

  List<AccountPersistenceEntity> findByActiveTrueOrderByCreatedAtAsc();
}
