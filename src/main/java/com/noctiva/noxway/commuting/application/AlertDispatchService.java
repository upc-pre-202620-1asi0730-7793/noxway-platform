package com.noctiva.noxway.commuting.application;

import com.noctiva.noxway.commuting.application.queryservices.CommuteQueryService.AlertView;
import com.noctiva.noxway.commuting.domain.model.aggregates.Alert;
import com.noctiva.noxway.commuting.domain.model.aggregates.Commute;
import com.noctiva.noxway.commuting.domain.repositories.AlertRepository;
import com.noctiva.noxway.commuting.domain.repositories.CommuteRepository;
import com.noctiva.noxway.commuting.domain.services.AlertDeliveryGateway;
import com.noctiva.noxway.profiles.interfaces.acl.ProfileDirectoryFacade;
import com.noctiva.noxway.profiles.interfaces.acl.ProfileDirectoryFacade.AccountSummary;
import com.noctiva.noxway.profiles.interfaces.acl.ProfileDirectoryFacade.NotificationChannelView;
import com.noctiva.noxway.shared.application.result.ApplicationError;
import com.noctiva.noxway.shared.application.result.Result;
import com.noctiva.noxway.shared.domain.RuleViolation;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertDispatchService {

  private final AlertRepository alertRepository;
  private final CommuteRepository commuteRepository;
  private final ProfileDirectoryFacade profileDirectory;
  private final AlertDeliveryGateway gateway;
  private final Clock clock;

  public AlertDispatchService(
      AlertRepository alertRepository,
      CommuteRepository commuteRepository,
      ProfileDirectoryFacade profileDirectory,
      AlertDeliveryGateway gateway,
      Clock clock) {
    this.alertRepository = alertRepository;
    this.commuteRepository = commuteRepository;
    this.profileDirectory = profileDirectory;
    this.gateway = gateway;
    this.clock = clock;
  }

  @Transactional
  public int dispatch() {
    int processed = 0;
    Instant now = clock.instant();
    for (var alert : alertRepository.findByStatus("PENDING_PROVIDER")) {
      var commute = commuteRepository.findById(alert.getCommuteId()).orElse(null);
      if (commute == null) {
        continue;
      }
      var prefs = profileDirectory.notificationPreferencesFor(alert.getContactId());
      var channelPref =
          prefs.stream()
              .filter(p -> p.channel().equals(alert.getChannel()) && p.enabled())
              .findFirst();
      boolean canAccompany =
          profileDirectory.isActiveTrustLink(commute.getWorkerId(), alert.getContactId());
      if (!canAccompany || channelPref.isEmpty()) {
        alert.markSuppressed();
        alertRepository.save(alert);
        processed++;
        continue;
      }
      var target = profileDirectory.findById(alert.getContactId()).orElse(null);
      if (target == null) {
        alert.markSuppressed();
        alertRepository.save(alert);
        processed++;
        continue;
      }
      boolean priority = isPriorityNow(channelPref.get(), now);
      var result =
          gateway.deliver(
              alert.getChannel(),
              target.email(),
              target.phone(),
              alert.getMessage(),
              alert.getId().toString(),
              priority);
      if (result == AlertDeliveryGateway.Result.DELIVERED) {
        alert.markDelivered(now);
        alertRepository.save(alert);
        processed++;
      } else if (result == AlertDeliveryGateway.Result.FAILED) {
        alert.markFailed();
        alertRepository.save(alert);
        processed++;
      }
    }
    return processed;
  }

  @Transactional(readOnly = true)
  public Result<List<AlertView>, ApplicationError> queue(UUID actorId, boolean isStaff) {
    Map<UUID, Commute> commuteMap =
        commuteRepository.findAll().stream().collect(Collectors.toMap(Commute::getId, c -> c));
    var list =
        alertRepository.findAll().stream()
            .filter(a -> !"IN_APP".equals(a.getChannel()))
            .filter(
                a -> {
                  if (isStaff) {
                    return true;
                  }
                  var commute = commuteMap.get(a.getCommuteId());
                  return commute != null
                      && (commute.getWorkerId().equals(actorId)
                          || profileDirectory.isActiveTrustLink(commute.getWorkerId(), actorId));
                })
            .sorted(Comparator.comparing(Alert::getCreatedAt).reversed())
            .map(
                a -> {
                  var commute = commuteMap.get(a.getCommuteId());
                  UUID workerId = commute != null ? commute.getWorkerId() : null;
                  String workerName =
                      workerId == null
                          ? ""
                          : profileDirectory
                              .findById(workerId)
                              .map(AccountSummary::fullName)
                              .orElse("");
                  return new AlertView(
                      a.getId(),
                      a.getCommuteId(),
                      a.getIncidentId(),
                      workerId,
                      workerName,
                      a.getContactId(),
                      a.getChannel(),
                      a.getStatus(),
                      a.getMessage(),
                      a.getDeliveredAt(),
                      a.getCreatedAt());
                })
            .toList();
    return Result.success(list);
  }

  @Transactional
  public Result<Alert, ApplicationError> retry(UUID alertId, UUID actorId, boolean isStaff) {
    var alertOpt = alertRepository.findById(alertId);
    if (alertOpt.isEmpty()) {
      return Result.failure(
          new ApplicationError.NotFoundError("commuting.alert.not_found", "Alert not found"));
    }
    var alert = alertOpt.get();
    var commute = commuteRepository.findById(alert.getCommuteId()).orElse(null);
    boolean authorized =
        isStaff
            || (commute != null
                && (commute.getWorkerId().equals(actorId)
                    || profileDirectory.isActiveTrustLink(commute.getWorkerId(), actorId)));
    if (!authorized) {
      return Result.failure(
          new ApplicationError.ForbiddenError("Not authorized to retry this alert delivery"));
    }
    try {
      alert.retry();
      return Result.success(alertRepository.save(alert));
    } catch (RuleViolation ex) {
      return Result.failure(new ApplicationError.BusinessRuleError(ex.getMessage()));
    }
  }

  private static boolean isPriorityNow(NotificationChannelView pref, Instant now) {
    if (pref.priorityStart() == null
        || pref.priorityStart().isBlank()
        || pref.priorityEnd() == null
        || pref.priorityEnd().isBlank()) {
      return false;
    }
    try {
      ZoneId zone =
          (pref.timeZone() == null || pref.timeZone().isBlank())
              ? ZoneId.of("America/Lima")
              : ZoneId.of(pref.timeZone());
      LocalTime current = now.atZone(zone).toLocalTime();
      LocalTime start = LocalTime.parse(pref.priorityStart());
      LocalTime end = LocalTime.parse(pref.priorityEnd());
      if (!start.isAfter(end)) {
        return !current.isBefore(start) && !current.isAfter(end);
      }
      return !current.isBefore(start) || !current.isAfter(end);
    } catch (Exception ex) {
      return false;
    }
  }
}
