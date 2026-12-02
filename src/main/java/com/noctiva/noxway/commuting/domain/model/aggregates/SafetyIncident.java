package com.noctiva.noxway.commuting.domain.model.aggregates;

import static com.noctiva.noxway.shared.domain.Rules.require;

import com.noctiva.noxway.commuting.domain.model.events.SafetyIncidentTriggeredEvent;
import com.noctiva.noxway.shared.domain.model.aggregates.AbstractDomainAggregateRoot;
import com.noctiva.noxway.shared.domain.model.valueobjects.Coordinate;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public class SafetyIncident extends AbstractDomainAggregateRoot<SafetyIncident> {

  private static final Set<String> ALLOWED_SEVERITIES = Set.of("LOW", "MEDIUM", "CRITICAL");

  private final UUID id;
  private final UUID commuteId;
  private final UUID workerId;
  private final String type;
  private final String severity;
  private final String description;
  private final Double latitude;
  private final Double longitude;
  private final boolean policeDispatched;
  private final String notifiedPoliceStation;
  private final Double policeDistanceKm;
  private String status;
  private final Instant reportedAt;
  private final Instant createdAt;
  private final long version;

  private SafetyIncident(
      UUID id,
      UUID commuteId,
      UUID workerId,
      String type,
      String severity,
      String description,
      Double latitude,
      Double longitude,
      boolean policeDispatched,
      String notifiedPoliceStation,
      Double policeDistanceKm,
      String status,
      Instant reportedAt,
      Instant createdAt,
      long version) {
    this.id = id;
    this.commuteId = commuteId;
    this.workerId = workerId;
    this.type = type;
    this.severity = severity;
    this.description = description;
    this.latitude = latitude;
    this.longitude = longitude;
    this.policeDispatched = policeDispatched;
    this.notifiedPoliceStation = notifiedPoliceStation;
    this.policeDistanceKm = policeDistanceKm;
    this.status = status;
    this.reportedAt = reportedAt;
    this.createdAt = createdAt;
    this.version = version;
  }

  public static SafetyIncident report(
      UUID commuteId,
      UUID workerId,
      String type,
      String severity,
      String description,
      Double latitude,
      Double longitude,
      boolean policeDispatched,
      String notifiedPoliceStation,
      Double policeDistanceKm,
      UUID policeServicePointId,
      Instant reportedAt) {
    Objects.requireNonNull(commuteId);
    Objects.requireNonNull(workerId);
    require(description != null && !description.isBlank(), "Incident description is required");
    String normalizedSeverity = normalizeSeverity(severity);
    if (latitude != null || longitude != null) {
      require(latitude != null && longitude != null, "Both latitude and longitude are required");
      new Coordinate(latitude, longitude);
    }
    var incident =
        new SafetyIncident(
            UUID.randomUUID(),
            commuteId,
            workerId,
            type,
            normalizedSeverity,
            description.trim(),
            latitude,
            longitude,
            policeDispatched,
            notifiedPoliceStation,
            policeDistanceKm,
            "OPEN",
            reportedAt,
            Instant.now(),
            0L);
    incident.registerEvent(
        new SafetyIncidentTriggeredEvent(
            incident.id,
            commuteId,
            workerId,
            type,
            normalizedSeverity,
            incident.description,
            latitude,
            longitude,
            policeDispatched,
            notifiedPoliceStation,
            policeDistanceKm,
            policeServicePointId,
            reportedAt));
    return incident;
  }

  public static SafetyIncident create(
      UUID commuteId,
      UUID workerId,
      String type,
      String description,
      String status,
      Instant reportedAt) {
    return new SafetyIncident(
        UUID.randomUUID(),
        commuteId,
        workerId,
        type,
        "MEDIUM",
        description,
        null,
        null,
        false,
        null,
        null,
        status,
        reportedAt,
        Instant.now(),
        0L);
  }

  public static SafetyIncident reconstitute(
      UUID id,
      UUID commuteId,
      UUID workerId,
      String type,
      String severity,
      String description,
      Double latitude,
      Double longitude,
      boolean policeDispatched,
      String notifiedPoliceStation,
      Double policeDistanceKm,
      String status,
      Instant reportedAt,
      Instant createdAt,
      long version) {
    return new SafetyIncident(
        id,
        commuteId,
        workerId,
        type,
        severity == null || severity.isBlank() ? "MEDIUM" : severity,
        description,
        latitude,
        longitude,
        policeDispatched,
        notifiedPoliceStation,
        policeDistanceKm,
        status,
        reportedAt,
        createdAt,
        version);
  }

  public static String normalizeSeverity(String severity) {
    String normalized =
        (severity == null || severity.isBlank())
            ? "MEDIUM"
            : severity.trim().toUpperCase(Locale.ROOT);
    require(ALLOWED_SEVERITIES.contains(normalized), "Severity must be LOW, MEDIUM, or CRITICAL");
    return normalized;
  }

  public void resolve() {
    require("OPEN".equals(status), "Incident is already resolved");
    this.status = "RESOLVED";
  }

  public UUID getId() {
    return id;
  }

  public UUID getCommuteId() {
    return commuteId;
  }

  public UUID getWorkerId() {
    return workerId;
  }

  public String getType() {
    return type;
  }

  public String getSeverity() {
    return severity;
  }

  public String getDescription() {
    return description;
  }

  public Double getLatitude() {
    return latitude;
  }

  public Double getLongitude() {
    return longitude;
  }

  public boolean isPoliceDispatched() {
    return policeDispatched;
  }

  public String getNotifiedPoliceStation() {
    return notifiedPoliceStation;
  }

  public Double getPoliceDistanceKm() {
    return policeDistanceKm;
  }

  public String getStatus() {
    return status;
  }

  public Instant getReportedAt() {
    return reportedAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public long getVersion() {
    return version;
  }
}
