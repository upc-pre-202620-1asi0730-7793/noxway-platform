package com.noctiva.noxway.commuting.interfaces.rest.resources;

import java.time.Instant;
import java.util.UUID;

public record SafetyIncidentResource(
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
    Instant createdAt) {}
