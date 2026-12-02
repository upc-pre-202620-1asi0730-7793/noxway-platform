package com.noctiva.noxway.community.application.internal.outboundservices.acl;

import com.noctiva.noxway.community.domain.model.aggregates.ServicePoint;
import com.noctiva.noxway.community.domain.model.valueobjects.OpeningHours;
import com.noctiva.noxway.community.domain.repositories.ServicePointRepository;
import com.noctiva.noxway.community.interfaces.acl.EmergencyServicesDirectory;
import java.util.Comparator;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resolves the nearest approved police station from community service points using Haversine distance.
 */
@Service
@Transactional(readOnly = true)
public class EmergencyServicesDirectoryImpl implements EmergencyServicesDirectory {

  private static final UUID FALLBACK_PNP_ID =
      UUID.fromString("00000000-0000-0000-0000-000000000105");
  private static final String FALLBACK_PNP_NAME = "Central de Emergencias PNP 105 - Lima";
  private static final double FALLBACK_PNP_LAT = -12.0519;
  private static final double FALLBACK_PNP_LON = -77.0422;

  private final ServicePointRepository serviceRepository;

  public EmergencyServicesDirectoryImpl(ServicePointRepository serviceRepository) {
    this.serviceRepository = serviceRepository;
  }

  @Override
  public NearestPoliceStationView findNearestPoliceStation(double latitude, double longitude) {
    return serviceRepository.findByStatus("APPROVED").stream()
        .filter(sp -> "POLICE_STATION".equals(sp.getType()))
        .min(
            Comparator.comparingDouble(
                sp -> OpeningHours.distanceKm(latitude, longitude, sp.getLatitude(), sp.getLongitude())))
        .map(sp -> toView(sp, latitude, longitude))
        .orElseGet(
            () -> {
              double dist =
                  OpeningHours.distanceKm(latitude, longitude, FALLBACK_PNP_LAT, FALLBACK_PNP_LON);
              return new NearestPoliceStationView(
                  FALLBACK_PNP_ID,
                  FALLBACK_PNP_NAME,
                  FALLBACK_PNP_LAT,
                  FALLBACK_PNP_LON,
                  roundDistance(dist),
                  "105");
            });
  }

  private static NearestPoliceStationView toView(
      ServicePoint sp, double originLat, double originLon) {
    double dist = OpeningHours.distanceKm(originLat, originLon, sp.getLatitude(), sp.getLongitude());
    return new NearestPoliceStationView(
        sp.getId(),
        sp.getName(),
        sp.getLatitude(),
        sp.getLongitude(),
        roundDistance(dist),
        "105");
  }

  private static double roundDistance(double km) {
    return Math.round(km * 100.0) / 100.0;
  }
}
