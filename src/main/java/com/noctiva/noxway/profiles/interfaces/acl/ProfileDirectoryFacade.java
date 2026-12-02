package com.noctiva.noxway.profiles.interfaces.acl;

import com.noctiva.noxway.shared.application.result.ApplicationError;
import com.noctiva.noxway.shared.application.result.Result;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Anti-Corruption Layer facade exposing profile, trust-link, and notification preference lookups
 * to sibling bounded contexts.
 */
public interface ProfileDirectoryFacade {

  Optional<AccountSummary> findById(UUID accountId);

  Optional<AccountSummary> findByEmail(String email);

  Optional<AccountCredentials> findCredentialsByEmail(String email);

  Result<AccountSummary, ApplicationError> registerAccount(
      String email,
      String passwordHash,
      String fullName,
      String phone,
      String role,
      String shiftType,
      String shiftStart,
      String shiftEnd,
      String timeZone);

  boolean updatePasswordHash(UUID accountId, String newPasswordHash);

  boolean existsActiveWorker(UUID accountId);

  boolean isActiveTrustLink(UUID workerId, UUID contactId);

  List<UUID> activeContactIdsForWorker(UUID workerId);

  List<UUID> activeWorkerIdsForContact(UUID contactId);

  List<NotificationChannelView> notificationPreferencesFor(UUID accountId);

  record AccountSummary(
      UUID id,
      String email,
      String fullName,
      String phone,
      String role,
      String shiftType,
      String shiftStart,
      String shiftEnd,
      String timeZone,
      boolean active) {}

  record AccountCredentials(
      UUID id,
      String email,
      String fullName,
      String role,
      String passwordHash,
      boolean active) {}

  record NotificationChannelView(
      String channel, boolean enabled, String priorityStart, String priorityEnd, String timeZone) {}
}
