package com.flight.util;

import java.util.concurrent.ThreadLocalRandom;

public final class FlightNoGenerator {

    private static final int FLIGHT_NUMBER_MIN = 1000;
    private static final int FLIGHT_NUMBER_MAX = 10000;

    private FlightNoGenerator() {
    }

    /**
     * Generate a flight number from an airline code and a random 4-digit number.
     *
     * @param airlineCode e.g. "CA"
     * @return e.g. "CA1234"
     */
    public static String generate(String airlineCode) {
        int number = ThreadLocalRandom.current().nextInt(FLIGHT_NUMBER_MIN, FLIGHT_NUMBER_MAX);
        return airlineCode + number;
    }
}
