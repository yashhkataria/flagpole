package io.github.yashhkataria.flagpole.core.operator;

/** Great-circle distance for {@code withinRadiusKm} (design section 5). */
public final class Geo {

  /** Mean Earth radius in km (IUGG); the design fixes it so every SDK agrees at the boundary. */
  public static final double EARTH_RADIUS_KM = 6371.0;

  private Geo() {}

  /** The haversine distance in km between two points given in decimal degrees. */
  public static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
    double dLat = Math.toRadians(lat2 - lat1);
    double dLon = Math.toRadians(lon2 - lon1);
    double a =
        Math.sin(dLat / 2) * Math.sin(dLat / 2)
            + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2)
                * Math.sin(dLon / 2);
    return 2 * EARTH_RADIUS_KM * Math.asin(Math.min(1.0, Math.sqrt(a)));
  }
}
