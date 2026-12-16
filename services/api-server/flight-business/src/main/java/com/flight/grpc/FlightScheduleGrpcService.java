package com.flight.grpc;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.entity.Airport;
import com.flight.entity.Flight;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import com.flight.service.CapacityOptimizer;
import com.flight.service.DemandForecastService;
import com.flight.service.FlightService;
import flight.FlightSchedule;
import flight.FlightScheduleServiceGrpc;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.devh.boot.grpc.server.service.GrpcService;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * gRPC service implementation for the FlightScheduleService defined in
 * {@code flight_schedule.proto}.
 * <p>
 * Provides three RPC endpoints:
 * <ul>
 *   <li>{@code GetSchedule} -- fetch flights by date range and optional route filter</li>
 *   <li>{@code OptimizeSchedule} -- delegate to the Python AI capacity optimizer</li>
 *   <li>{@code PredictDemand} -- delegate to the Python AI demand forecasting pipeline</li>
 * </ul>
 * <p>
 * Runs on gRPC port {@code 9090} (separate from HTTP port 8080).
 */
@Slf4j
@GrpcService
@RequiredArgsConstructor
public class FlightScheduleGrpcService extends FlightScheduleServiceGrpc.FlightScheduleServiceImplBase {

    private final FlightService flightService;
    private final DemandForecastService demandForecastService;
    private final CapacityOptimizer capacityOptimizer;
    private final FlightMapper flightMapper;
    private final AirportMapper airportMapper;

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");
    private static final int TOTAL_CAPACITY = 208;

    // -----------------------------------------------------------------------
    // GetSchedule
    // -----------------------------------------------------------------------

    /**
     * Fetch flight instances for a date range with optional route filters.
     * Uses batch airport lookups to avoid N+1 queries.
     */
    @Override
    public void getSchedule(FlightSchedule.ScheduleRequest request,
                            StreamObserver<FlightSchedule.ScheduleResponse> responseObserver) {
        try {
            LocalDate startDate = parseDate(request.getStartDate());
            LocalDate endDate = parseDate(request.getEndDate());
            List<String> routeFilters = request.getRoutesList();

            LocalDateTime startDateTime = LocalDateTime.of(startDate, LocalTime.MIN);
            LocalDateTime endDateTime = LocalDateTime.of(endDate, LocalTime.MAX);

            // Query flights within the date range
            List<Flight> flights = flightMapper.selectList(
                    new LambdaQueryWrapper<Flight>()
                            .ge(Flight::getDepartureTime, startDateTime)
                            .le(Flight::getDepartureTime, endDateTime)
            );

            // Filter by route keys if specified
            if (routeFilters != null && !routeFilters.isEmpty()) {
                flights = filterByRoutes(flights, routeFilters);
            }

            // Batch-resolve airports for all flights at once
            Map<Long, Airport> airportCache = buildAirportCache(flights);

            // Build response
            FlightSchedule.ScheduleResponse.Builder responseBuilder =
                    FlightSchedule.ScheduleResponse.newBuilder();
            for (Flight f : flights) {
                FlightSchedule.FlightInstance fi = buildFlightInstance(f, airportCache);
                if (fi != null) {
                    responseBuilder.addFlights(fi);
                }
            }
            responseBuilder.setTotalCount(responseBuilder.getFlightsCount());

            log.debug("GetSchedule: {} to {}, {} routes filtered -> {} flights",
                    request.getStartDate(), request.getEndDate(),
                    routeFilters != null ? routeFilters.size() : 0,
                    responseBuilder.getFlightsCount());

            responseObserver.onNext(responseBuilder.build());
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.error("GetSchedule RPC failed", e);
            responseObserver.onError(io.grpc.Status.INTERNAL
                    .withDescription("GetSchedule failed: " + e.getMessage())
                    .withCause(e)
                    .asRuntimeException());
        }
    }

    // -----------------------------------------------------------------------
    // OptimizeSchedule
    // -----------------------------------------------------------------------

    /**
     * Run the capacity optimizer and return a structured plan summary.
     * Delegates to {@link CapacityOptimizer} which calls the Python AI service.
     */
    @Override
    public void optimizeSchedule(FlightSchedule.OptimizeRequest request,
                                  StreamObserver<FlightSchedule.OptimizeResponse> responseObserver) {
        try {
            String startDate = request.getStartDate();
            String endDate = request.getEndDate();
            int fleetHours = request.getFleetHours();
            String strategy = defaultIfBlank(request.getStrategy(), "auto");

            Map<String, Object> result = capacityOptimizer.optimize(startDate, endDate, fleetHours, strategy);

            FlightSchedule.OptimizeResponse response = FlightSchedule.OptimizeResponse.newBuilder()
                    .setTotalFlights(toInt(result.get("total_flights")))
                    .setTotalRevenue(toDouble(result.get("total_revenue")))
                    .setProfit(toDouble(result.get("profit")))
                    .setLoadFactor(toDouble(result.get("load_factor")))
                    .setSolverUsed(String.valueOf(result.getOrDefault("solver_used", strategy)))
                    .build();

            responseObserver.onNext(response);
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.error("OptimizeSchedule RPC failed", e);
            responseObserver.onError(io.grpc.Status.INTERNAL
                    .withDescription("OptimizeSchedule failed: " + e.getMessage())
                    .withCause(e)
                    .asRuntimeException());
        }
    }

    // -----------------------------------------------------------------------
    // PredictDemand
    // -----------------------------------------------------------------------

    /**
     * Predict passenger demand for a route over a date range.
     * Delegates to {@link DemandForecastService} which calls the Python AI service.
     */
    @Override
    public void predictDemand(FlightSchedule.DemandRequest request,
                               StreamObserver<FlightSchedule.DemandResponse> responseObserver) {
        try {
            String route = request.getRoute();
            String startDate = request.getStartDate();
            String endDate = request.getEndDate();

            List<Map<String, Object>> predictions =
                    demandForecastService.predictDemand(route, startDate, endDate);

            FlightSchedule.DemandResponse.Builder responseBuilder =
                    FlightSchedule.DemandResponse.newBuilder().setRoute(route);

            for (Map<String, Object> pt : predictions) {
                FlightSchedule.DemandPoint dp = FlightSchedule.DemandPoint.newBuilder()
                        .setDate(String.valueOf(pt.getOrDefault("date", "")))
                        .setDemand(toDouble(pt.get("demand")))
                        .setLowerBound(toDouble(pt.get("lower_bound")))
                        .setUpperBound(toDouble(pt.get("upper_bound")))
                        .build();
                responseBuilder.addPredictions(dp);
            }

            log.debug("PredictDemand: route={}, {} to {} -> {} points",
                    route, startDate, endDate, responseBuilder.getPredictionsCount());

            responseObserver.onNext(responseBuilder.build());
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.error("PredictDemand RPC failed", e);
            responseObserver.onError(io.grpc.Status.INTERNAL
                    .withDescription("PredictDemand failed: " + e.getMessage())
                    .withCause(e)
                    .asRuntimeException());
        }
    }

    // -----------------------------------------------------------------------
    // Private helpers
    // -----------------------------------------------------------------------

    /**
     * Build a batch-loaded airport cache from all departure/arrival IDs
     * referenced by the given flights.
     */
    private Map<Long, Airport> buildAirportCache(List<Flight> flights) {
        Set<Long> airportIds = flights.stream()
                .flatMap(f -> {
                    java.util.Set<Long> ids = new java.util.HashSet<>();
                    if (f.getDepartureAirportId() != null) {
                        ids.add(f.getDepartureAirportId());
                    }
                    if (f.getArrivalAirportId() != null) {
                        ids.add(f.getArrivalAirportId());
                    }
                    return ids.stream();
                })
                .collect(Collectors.toSet());

        if (airportIds.isEmpty()) {
            return Collections.emptyMap();
        }

        return airportMapper.selectBatchIds(airportIds).stream()
                .collect(Collectors.toMap(Airport::getId, a -> a));
    }

    /**
     * Filter flights to only those whose departure-arrival route key
     * matches one of the given route filters (e.g. "PEK-CAN").
     */
    private List<Flight> filterByRoutes(List<Flight> flights, List<String> routeFilters) {
        if (routeFilters == null || routeFilters.isEmpty()) {
            return flights;
        }

        Map<Long, Airport> cache = buildAirportCache(flights);

        return flights.stream()
                .filter(f -> {
                    Airport dep = cache.get(f.getDepartureAirportId());
                    Airport arr = cache.get(f.getArrivalAirportId());
                    if (dep == null || arr == null) {
                        return false;
                    }
                    String key = dep.getCode() + "-" + arr.getCode();
                    return routeFilters.contains(key);
                })
                .collect(Collectors.toList());
    }

    /**
     * Build a {@link FlightSchedule.FlightInstance} proto message from a Flight entity,
     * using the provided airport cache for code/name resolution.
     */
    private FlightSchedule.FlightInstance buildFlightInstance(Flight flight,
                                                               Map<Long, Airport> airportCache) {
        try {
            Airport dep = airportCache.get(flight.getDepartureAirportId());
            Airport arr = airportCache.get(flight.getArrivalAirportId());

            FlightSchedule.FlightInstance.Builder builder =
                    FlightSchedule.FlightInstance.newBuilder()
                            .setFlightNo(flight.getFlightNo() != null ? flight.getFlightNo() : "");

            if (dep != null) {
                builder.setDepAirport(dep.getCode() != null ? dep.getCode() : "");
            }
            if (arr != null) {
                builder.setArrAirport(arr.getCode() != null ? arr.getCode() : "");
            }

            if (flight.getDepartureTime() != null) {
                builder.setDepTime(flight.getDepartureTime().format(TIME_FMT));
            }
            if (flight.getArrivalTime() != null) {
                builder.setArrTime(flight.getArrivalTime().format(TIME_FMT));
            }

            // Capacity: total seats = economy (180) + business (20) + first (8) = 208
            builder.setCapacity(TOTAL_CAPACITY);

            // Price: set a default; real price lookup would require seat data
            builder.setPrice(0.0);

            return builder.build();
        } catch (Exception e) {
            log.warn("Failed to build FlightInstance for flight id={}", flight.getId(), e);
            return null;
        }
    }

    // --- Type conversion helpers ---

    private static int toInt(Object val) {
        if (val instanceof Number) {
            return ((Number) val).intValue();
        }
        if (val instanceof String) {
            try {
                return Integer.parseInt((String) val);
            } catch (NumberFormatException ignored) {
            }
        }
        return 0;
    }

    private static double toDouble(Object val) {
        if (val instanceof Number) {
            return ((Number) val).doubleValue();
        }
        if (val instanceof String) {
            try {
                return Double.parseDouble((String) val);
            } catch (NumberFormatException ignored) {
            }
        }
        return 0.0;
    }

    private static LocalDate parseDate(String dateStr) {
        if (dateStr == null || dateStr.isBlank()) {
            throw new IllegalArgumentException("Date must not be null or blank");
        }
        return LocalDate.parse(dateStr, DATE_FMT);
    }

    private static String defaultIfBlank(String value, String defaultValue) {
        return (value == null || value.isBlank()) ? defaultValue : value;
    }
}