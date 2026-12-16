package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.flight.config.FlightApiConfig;
import com.flight.entity.Airline;
import com.flight.entity.Airport;
import com.flight.entity.Flight;
import com.flight.mapper.AirlineMapper;
import com.flight.mapper.AirportMapper;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
@Slf4j
public class AviationStackService {

    private final RestTemplate restTemplate;
    private final FlightApiConfig flightApiConfig;
    private final AirportMapper airportMapper;
    private final AirlineMapper airlineMapper;

    /** Default luggage allowance in kilograms for AviationStack flights. */
    private static final int DEFAULT_LUGGAGE_ALLOWANCE_KG = 20;

    /**
     * Search real flights from AviationStack API.
     * Protected by circuit breaker to prevent cascade failures when the API is down.
     *
     * @return List of Flight entities, or empty list if the API call fails
     */
    @CircuitBreaker(name = "aviation-api", fallbackMethod = "searchFlightsFallback")
    public List<Flight> searchFlights(String from, String to, String date) {
        try {
            String url = flightApiConfig.getBaseUrl()
                    + "/flights?access_key={apiKey}&dep_iata={from}&arr_iata={to}&flight_date={date}";

            AviationStackResponse response = restTemplate.getForObject(
                    url, AviationStackResponse.class,
                    flightApiConfig.getApiKey(), from, to, date);

            if (response == null || response.getData() == null || response.getData().isEmpty()) {
                log.warn("AviationStack API returned no data for {} -> {} on {}", from, to, date);
                return Collections.emptyList();
            }

            List<Flight> flights = new ArrayList<>();
            for (FlightData fd : response.getData()) {
                Flight flight = mapToFlight(fd);
                if (flight != null) {
                    flights.add(flight);
                }
            }

            log.info("AviationStack API returned {} flights for {} -> {} on {}", flights.size(), from, to, date);
            return flights;

        } catch (Exception e) {
            log.error("Failed to call AviationStack API for {} -> {} on {}: {}", from, to, date, e.getMessage());
            throw e;  // Let circuit breaker handle it
        }
    }

    /**
     * Fallback method when AviationStack API is unavailable or circuit breaker is open.
     * Returns empty list to allow graceful degradation.
     */
    public List<Flight> searchFlightsFallback(String from, String to, String date, Throwable throwable) {
        log.warn("AviationStack API circuit breaker triggered for {} -> {} on {}: {}",
                from, to, date, throwable.getMessage());
        return Collections.emptyList();
    }

    /**
     * Map AviationStack FlightData to Flight entity.
     */
    private Flight mapToFlight(FlightData fd) {
        try {
            if (fd.getDeparture() == null || fd.getArrival() == null
                    || fd.getFlight() == null || fd.getAirline() == null) {
                return null;
            }

            // Look up airport by IATA code
            Airport depAirport = airportMapper.selectOne(
                    new LambdaQueryWrapper<Airport>().eq(Airport::getCode, fd.getDeparture().getIata()));
            Airport arrAirport = airportMapper.selectOne(
                    new LambdaQueryWrapper<Airport>().eq(Airport::getCode, fd.getArrival().getIata()));

            if (depAirport == null || arrAirport == null) {
                log.warn("Airport not found in DB for IATA: dep={}, arr={}",
                        fd.getDeparture().getIata(), fd.getArrival().getIata());
                return null;
            }

            // Look up airline by IATA code
            Airline airline = airlineMapper.selectOne(
                    new LambdaQueryWrapper<Airline>().eq(Airline::getCode, fd.getAirline().getIata()));
            if (airline == null) {
                log.warn("Airline not found in DB for IATA: {}", fd.getAirline().getIata());
                return null;
            }

            // Parse departure / arrival times
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss[XXX]");
            LocalDateTime depTime = LocalDateTime.parse(fd.getDeparture().getScheduled(), formatter);
            LocalDateTime arrTime = LocalDateTime.parse(fd.getArrival().getScheduled(), formatter);

            // Calculate duration in minutes
            long durationMinutes = Duration.between(depTime, arrTime).toMinutes();

            // Map flight status
            String status = mapStatus(fd.getFlightStatus());

            Flight flight = new Flight();
            flight.setFlightNo(fd.getFlight().getIata());
            flight.setAirlineId(airline.getId());
            flight.setDepartureAirportId(depAirport.getId());
            flight.setArrivalAirportId(arrAirport.getId());
            flight.setDepartureTime(depTime);
            flight.setDepDate(depTime.toLocalDate());
            flight.setArrivalTime(arrTime);
            flight.setDurationMinutes((int) durationMinutes);
            flight.setStatus(status);
            flight.setAircraftType(fd.getAircraft() != null ? fd.getAircraft().getIata() : null);
            flight.setIsDirect(true);
            flight.setLuggageAllowance(DEFAULT_LUGGAGE_ALLOWANCE_KG);
            flight.setDataSource("AVIATIONSTACK");

            return flight;

        } catch (Exception e) {
            log.warn("Failed to map AviationStack flight data: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Map AviationStack flight_status to system status.
     */
    private String mapStatus(String flightStatus) {
        if (flightStatus == null) {
            return "NORMAL";
        }
        switch (flightStatus.toLowerCase(Locale.ROOT)) {
            case "active":
            case "scheduled":
                return "NORMAL";
            case "delayed":
                return "DELAYED";
            case "cancelled":
                return "CANCELLED";
            default:
                return "NORMAL";
        }
    }

    // ---------- DTO classes for AviationStack API JSON response ----------

    @Data
    public static class AviationStackResponse {
        private List<FlightData> data;
    }

    @Data
    public static class FlightData {
        @JsonProperty("flight_date")
        private String flightDate;

        @JsonProperty("flight_status")
        private String flightStatus;

        private Departure departure;
        private Arrival arrival;
        private AirlineInfo airline;
        private FlightInfo flight;
        private Aircraft aircraft;
    }

    @Data
    public static class Departure {
        private String airport;
        private String iata;
        private String scheduled;
    }

    @Data
    public static class Arrival {
        private String airport;
        private String iata;
        private String scheduled;
    }

    @Data
    public static class AirlineInfo {
        @JsonProperty("airline_name")
        private String airlineName;
        private String iata;
    }

    @Data
    public static class FlightInfo {
        private String number;
        private String iata;
    }

    @Data
    public static class Aircraft {
        private String iata;
    }
}