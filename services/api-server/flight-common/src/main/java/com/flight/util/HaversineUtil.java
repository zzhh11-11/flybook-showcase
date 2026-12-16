package com.flight.util;

/**
 * Haversine distance calculator for airport pairs.
 *
 * Computes great-circle distance between two points on Earth using
 * the Haversine formula, accurate to ~0.5% for aviation purposes.
 */
public final class HaversineUtil {

    private static final double EARTH_RADIUS_KM = 6371.0;
    private static final int SHORT_DISTANCE_KM = 500;
    private static final int MEDIUM_DISTANCE_KM = 1000;
    private static final int LONG_DISTANCE_KM = 2000;
    private static final int HALF_CIRCLE_DEGREES = 2;

    private HaversineUtil() {
    }

    /**
     * Calculate distance in kilometers between two lat/lng points.
     *
     * @param lat1 departure latitude
     * @param lng1 departure longitude
     * @param lat2 arrival latitude
     * @param lng2 arrival longitude
     * @return distance in kilometers
     */
    public static double distanceKm(double lat1, double lng1, double lat2, double lng2) {
        double deltaLat = Math.toRadians(lat2 - lat1);
        double deltaLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(deltaLat / HALF_CIRCLE_DEGREES) * Math.sin(deltaLat / HALF_CIRCLE_DEGREES)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(deltaLng / HALF_CIRCLE_DEGREES) * Math.sin(deltaLng / HALF_CIRCLE_DEGREES);
        double c = HALF_CIRCLE_DEGREES * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_KM * c;
    }

    /**
     * Get distance category for pricing tier.
     */
    public static String distanceCategory(double km) {
        if (km <= SHORT_DISTANCE_KM) {
            return "SHORT";
        }
        if (km <= MEDIUM_DISTANCE_KM) {
            return "MEDIUM";
        }
        if (km <= LONG_DISTANCE_KM) {
            return "LONG";
        }
        return "XLONG";
    }
}
