package com.noctiva.noxway.community.interfaces.acl;

import java.util.UUID;

/**
 * Anti-Corruption Layer exposing nearest approved emergency services (such as PNP police stations)
 * to sibling bounded contexts.
 */
public interface EmergencyServicesDirectory {

  NearestPoliceStationView findNearestPoliceStation(double latitude, double longitude);

  record NearestPoliceStationView(
      UUID servicePointId,
      String name,
      double latitude,
      double longitude,
      double distanceKm,
      String emergencyPhone) {}
}
