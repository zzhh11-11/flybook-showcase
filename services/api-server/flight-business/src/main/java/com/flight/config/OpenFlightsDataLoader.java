package com.flight.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.entity.Airline;
import com.flight.entity.Airport;
import com.flight.mapper.AirlineMapper;
import com.flight.mapper.AirportMapper;
import jakarta.annotation.PostConstruct;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Component
public class OpenFlightsDataLoader {

    private static final String AIRPORTS_PATH = "classpath:openflights/airports_cn.csv";
    private static final String AIRLINES_PATH = "classpath:openflights/airlines_cn.csv";
    private static final String ROUTES_PATH = "classpath:openflights/routes_cn.csv";
    private static final String PLANES_PATH = "classpath:openflights/planes_cn.csv";
    private static final int AIRPORT_MIN_FIELDS = 7;
    private static final int AIRPORT_CITY_INDEX = 3;
    private static final int AIRPORT_LATITUDE_INDEX = 4;
    private static final int AIRPORT_LONGITUDE_INDEX = 5;
    private static final int AIRPORT_TIMEZONE_INDEX = 6;
    private static final int AIRLINE_MIN_FIELDS = 4;
    private static final int AIRLINE_COUNTRY_INDEX = 3;
    private static final int ROUTE_MIN_FIELDS = 4;
    private static final int ROUTE_DURATION_INDEX = 3;

    private final ResourceLoader resourceLoader;
    private final AirportMapper airportMapper;
    private final AirlineMapper airlineMapper;

    private volatile boolean loaded;

    private final Map<String, AirportInfo> airports = new LinkedHashMap<>();
    private final Map<String, AirlineInfo> airlines = new LinkedHashMap<>();
    private final List<RouteInfo> routes = new ArrayList<>();
    private final Map<String, String> aircraftTypes = new LinkedHashMap<>();

    public OpenFlightsDataLoader(ResourceLoader resourceLoader,
                                  AirportMapper airportMapper,
                                  AirlineMapper airlineMapper) {
        this.resourceLoader = resourceLoader;
        this.airportMapper = airportMapper;
        this.airlineMapper = airlineMapper;
    }

    @PostConstruct
    public void loadData() {
        log.info("Starting to load OpenFlights China aviation dataset...");

        loadAirports();
        loadAirlines();
        loadRoutes();
        loadPlanes();

        loaded = true;
        log.info("OpenFlights data loaded: {} airports, {} airlines, {} routes, {} aircraft types",
                airports.size(), airlines.size(), routes.size(), aircraftTypes.size());
    }

    // ==================== CSV Loading ====================

    private void loadAirports() {
        Resource resource = resourceLoader.getResource(AIRPORTS_PATH);
        if (!resource.exists()) {
            log.warn("Airports CSV not found at {}, skipping", AIRPORTS_PATH);
            return;
        }
        // Preload existing airport codes — 1 query instead of N
        Set<String> existingCodes = new HashSet<>();
        try {
            List<Airport> existing = airportMapper.selectList(null);
            for (Airport a : existing) {
                existingCodes.add(a.getCode());
            }
        } catch (Exception e) {
            log.warn("Could not preload existing airports, falling back to per-record check: {}", e.getMessage());
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String header = reader.readLine(); // skip header
            if (header == null) {
                log.warn("Airports CSV is empty");
                return;
            }
            String line;
            int lineNum = 1;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                try {
                    String[] parts = parseCsvLine(line);
                    if (parts.length < AIRPORT_MIN_FIELDS) {
                        log.warn("Skipping airports CSV line {}: expected 7 fields, got {}", lineNum, parts.length);
                        continue;
                    }
                    AirportInfo airport = new AirportInfo(
                            parts[0].trim(),                     // code
                            parts[1].trim(),                     // nameCn
                            parts[2].trim(),                     // nameEn
                            parts[AIRPORT_CITY_INDEX].trim(),                     // cityCn
                            Double.parseDouble(parts[AIRPORT_LATITUDE_INDEX].trim()), // latitude
                            Double.parseDouble(parts[AIRPORT_LONGITUDE_INDEX].trim()), // longitude
                            Integer.parseInt(parts[AIRPORT_TIMEZONE_INDEX].trim())    // timezone
                    );
                    airports.put(airport.getCode(), airport);
                    // Persist only if not already in DB
                    if (!existingCodes.contains(airport.getCode())) {
                        persistAirport(airport);
                    }
                } catch (Exception e) {
                    log.warn("Skipping airports CSV line {}: {}", lineNum, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("Failed to read airports CSV: {}", e.getMessage());
        }
    }

    private void loadAirlines() {
        Resource resource = resourceLoader.getResource(AIRLINES_PATH);
        if (!resource.exists()) {
            log.warn("Airlines CSV not found at {}, skipping", AIRLINES_PATH);
            return;
        }
        // Preload existing airline codes — 1 query instead of N
        Set<String> existingCodes = new HashSet<>();
        try {
            List<Airline> existing = airlineMapper.selectList(null);
            for (Airline a : existing) {
                existingCodes.add(a.getCode());
            }
        } catch (Exception e) {
            log.warn("Could not preload existing airlines, falling back to per-record check: {}", e.getMessage());
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String header = reader.readLine(); // skip header
            if (header == null) {
                log.warn("Airlines CSV is empty");
                return;
            }
            String line;
            int lineNum = 1;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                try {
                    String[] parts = parseCsvLine(line);
                    if (parts.length < AIRLINE_MIN_FIELDS) {
                        log.warn("Skipping airlines CSV line {}: expected 4 fields, got {}", lineNum, parts.length);
                        continue;
                    }
                    AirlineInfo airline = new AirlineInfo(
                            parts[0].trim(), // code
                            parts[1].trim(), // nameCn
                            parts[2].trim(), // nameEn
                            parts[AIRLINE_COUNTRY_INDEX].trim()  // country
                    );
                    airlines.put(airline.getCode(), airline);
                    if (!existingCodes.contains(airline.getCode())) {
                        persistAirline(airline);
                    }
                } catch (Exception e) {
                    log.warn("Skipping airlines CSV line {}: {}", lineNum, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("Failed to read airlines CSV: {}", e.getMessage());
        }
    }

    private void loadRoutes() {
        Resource resource = resourceLoader.getResource(ROUTES_PATH);
        if (!resource.exists()) {
            log.warn("Routes CSV not found at {}, skipping", ROUTES_PATH);
            return;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String header = reader.readLine(); // skip header
            if (header == null) {
                log.warn("Routes CSV is empty");
                return;
            }
            String line;
            int lineNum = 1;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                try {
                    String[] parts = parseCsvLine(line);
                    if (parts.length < ROUTE_MIN_FIELDS) {
                        log.warn("Skipping routes CSV line {}: expected 4 fields, got {}", lineNum, parts.length);
                        continue;
                    }
                    RouteInfo route = new RouteInfo(
                            parts[0].trim(),                     // airline
                            parts[1].trim(),                     // from
                            parts[2].trim(),                     // to
                            Integer.parseInt(parts[ROUTE_DURATION_INDEX].trim())    // durationMinutes
                    );
                    routes.add(route);
                } catch (Exception e) {
                    log.warn("Skipping routes CSV line {}: {}", lineNum, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("Failed to read routes CSV: {}", e.getMessage());
        }
    }

    private void loadPlanes() {
        Resource resource = resourceLoader.getResource(PLANES_PATH);
        if (!resource.exists()) {
            log.warn("Planes CSV not found at {}, skipping", PLANES_PATH);
            return;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String header = reader.readLine(); // skip header
            if (header == null) {
                log.warn("Planes CSV is empty");
                return;
            }
            String line;
            int lineNum = 1;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                try {
                    String[] parts = parseCsvLine(line);
                    if (parts.length < 2) {
                        log.warn("Skipping planes CSV line {}: expected 2 fields, got {}", lineNum, parts.length);
                        continue;
                    }
                    aircraftTypes.put(parts[0].trim(), parts[1].trim());
                } catch (Exception e) {
                    log.warn("Skipping planes CSV line {}: {}", lineNum, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("Failed to read planes CSV: {}", e.getMessage());
        }
    }

    /**
     * Simple CSV line parser that respects quoted fields (handles commas inside quotes).
     */
    private String[] parseCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;

        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                inQuotes = !inQuotes;
            } else if (ch == ',' && !inQuotes) {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        fields.add(current.toString());
        return fields.toArray(new String[0]);
    }

    // ==================== Query Methods ====================

    /** Returns true if data has been loaded (or attempted). */
    public boolean isLoaded() {
        return loaded;
    }

    /** Get all Chinese airports, keyed by IATA code. */
    public Map<String, AirportInfo> getAirports() {
        return Collections.unmodifiableMap(airports);
    }

    /** Get an airport by IATA code. */
    public Optional<AirportInfo> getAirport(String iataCode) {
        return Optional.ofNullable(airports.get(iataCode));
    }

    /** Get the Chinese city name for a given airport IATA code. */
    public Optional<String> getCityName(String iataCode) {
        return Optional.ofNullable(airports.get(iataCode))
                .map(AirportInfo::getCityCn);
    }

    /** Get all Chinese airlines, keyed by IATA code. */
    public Map<String, AirlineInfo> getAirlines() {
        return Collections.unmodifiableMap(airlines);
    }

    /** Get an airline by IATA code. */
    public Optional<AirlineInfo> getAirline(String iataCode) {
        return Optional.ofNullable(airlines.get(iataCode));
    }

    /** Get all routes between two airports. */
    public List<RouteInfo> getRoutes(String from, String to) {
        List<RouteInfo> result = new ArrayList<>();
        for (RouteInfo route : routes) {
            if (route.getFrom().equals(from) && route.getTo().equals(to)) {
                result.add(route);
            }
        }
        return result;
    }

    /** Get all routes departing from an airport. */
    public List<RouteInfo> getRoutesFrom(String from) {
        List<RouteInfo> result = new ArrayList<>();
        for (RouteInfo route : routes) {
            if (route.getFrom().equals(from)) {
                result.add(route);
            }
        }
        return result;
    }

    /** Get flight duration in minutes; returns the default if no route is found. */
    public int getDurationOrDefault(String from, String to, int defaultDuration) {
        for (RouteInfo route : routes) {
            if (route.getFrom().equals(from) && route.getTo().equals(to)) {
                return route.getDurationMinutes();
            }
        }
        return defaultDuration;
    }

    /** Get all aircraft types, keyed by ICAO code. */
    public Map<String, String> getAircraftTypes() {
        return Collections.unmodifiableMap(aircraftTypes);
    }

    /** Get a random aircraft type code (e.g. "B738"). */
    public String getRandomAircraftType() {
        if (aircraftTypes.isEmpty()) {
            return "B738"; // sensible default
        }
        List<String> codes = new ArrayList<>(aircraftTypes.keySet());
        return codes.get(ThreadLocalRandom.current().nextInt(codes.size()));
    }

    // ==================== Inner Classes ====================

    @Data
    @AllArgsConstructor
    public static class AirportInfo {
        private String code;
        private String nameCn;
        private String nameEn;
        private String cityCn;
        private double latitude;
        private double longitude;
        private int timezone;
    }

    @Data
    @AllArgsConstructor
    public static class AirlineInfo {
        private String code;
        private String nameCn;
        private String nameEn;
        private String country;
    }

    @Data
    @AllArgsConstructor
    public static class RouteInfo {
        private String airline;
        private String from;
        private String to;
        private int durationMinutes;
    }

    private void persistAirport(AirportInfo info) {
        try {
            Airport existing = airportMapper.selectOne(
                new LambdaQueryWrapper<Airport>().eq(Airport::getCode, info.getCode()));
            if (existing != null) {
                return;
            }
            Airport a = new Airport();
            a.setCode(info.getCode());
            a.setName(info.getNameCn());
            a.setCity(info.getCityCn());
            airportMapper.insert(a);
        } catch (Exception e) {
            log.debug("Airport {} insert failed: {}", info.getCode(), e.getMessage());
        }
    }

    private void persistAirline(AirlineInfo info) {
        try {
            Airline existing = airlineMapper.selectOne(
                new LambdaQueryWrapper<Airline>().eq(Airline::getCode, info.getCode()));
            if (existing != null) {
                return;
            }
            Airline a = new Airline();
            a.setCode(info.getCode());
            a.setName(info.getNameCn());
            airlineMapper.insert(a);
        } catch (Exception e) {
            log.debug("Airline {} already exists or insert failed: {}", info.getCode(), e.getMessage());
        }
    }
}