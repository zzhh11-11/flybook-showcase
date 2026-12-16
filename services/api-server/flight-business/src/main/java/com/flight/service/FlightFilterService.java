package com.flight.service;

import com.flight.dto.request.FilterRequest;
import com.flight.dto.response.FlightVO;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class FlightFilterService {

    /**
     * Filter flights using Stream API by optional filter criteria.
     */
    public List<FlightVO> filter(List<FlightVO> flights, FilterRequest request) {
        if (flights == null || flights.isEmpty() || request == null) {
            return flights;
        }

        String cabinClass = request.getCabinClass();
        return flights.stream()
                .filter(f -> filterByAirlines(f, request.getAirlines()))
                .filter(f -> filterByDepartureTimeRange(f, request.getDepartureStart(), request.getDepartureEnd()))
                .filter(f -> filterByMaxDuration(f, request.getMaxDuration()))
                .filter(f -> filterByPriceRange(f, request.getPriceMin(), request.getPriceMax(), cabinClass))
                .filter(f -> filterByDirect(f, request.getIsDirect()))
                .filter(f -> filterByMinLuggage(f, request.getMinLuggage()))
                .collect(Collectors.toList());
    }

    /**
     * Sort flights by the given criteria. Default: departure time ascending.
     * Backward-compatible overload that defaults to economy cabin for price sorting.
     */
    public List<FlightVO> sort(List<FlightVO> flights, String sortBy) {
        return sort(flights, sortBy, null);
    }

    /**
     * Sort flights by the given criteria. Default: departure time ascending.
     *
     * @param cabinClass target cabin for price sorting (ECONOMY/BUSINESS/FIRST);
     *                   defaults to ECONOMY when null/blank
     */
    public List<FlightVO> sort(List<FlightVO> flights, String sortBy, String cabinClass) {
        if (flights == null || flights.isEmpty()) {
            return flights;
        }

        Comparator<FlightVO> comparator;
        if ("price".equalsIgnoreCase(sortBy) || "price_asc".equalsIgnoreCase(sortBy)) {
            comparator = Comparator.comparing(f -> getCabinPrice(f, cabinClass),
                    Comparator.nullsLast(Comparator.naturalOrder()));
        } else if ("price_desc".equalsIgnoreCase(sortBy)) {
            comparator = Comparator.comparing(f -> getCabinPrice(f, cabinClass),
                    Comparator.nullsLast(Comparator.reverseOrder()));
        } else if ("duration".equalsIgnoreCase(sortBy) || "duration_asc".equalsIgnoreCase(sortBy)) {
            comparator = Comparator.comparing(FlightVO::getDurationMinutes,
                    Comparator.nullsLast(Comparator.naturalOrder()));
        } else {
            // Default: departure time ascending
            comparator = Comparator.comparing(FlightVO::getDepartureTime,
                    Comparator.nullsLast(Comparator.naturalOrder()));
        }

        return flights.stream().sorted(comparator).collect(Collectors.toList());
    }

    private boolean filterByAirlines(FlightVO f, String[] airlines) {
        if (airlines == null || airlines.length == 0) {
            return true;
        }
        for (String airline : airlines) {
            if (airline != null && airline.equals(f.getAirlineCode())) {
                return true;
            }
        }
        return false;
    }

    private boolean filterByDepartureTimeRange(FlightVO f, String start, String end) {
        if (start == null && end == null) {
            return true;
        }
        if (f.getDepartureTime() == null) {
            return false;
        }

        LocalTime depTime = f.getDepartureTime().toLocalTime();

        if (start != null && !start.isEmpty()) {
            LocalTime startTime = LocalTime.parse(start);
            if (depTime.isBefore(startTime)) {
                return false;
            }
        }
        if (end != null && !end.isEmpty()) {
            LocalTime endTime = LocalTime.parse(end);
            if (depTime.isAfter(endTime)) {
                return false;
            }
        }
        return true;
    }

    private boolean filterByMaxDuration(FlightVO f, Integer maxDuration) {
        if (maxDuration == null) {
            return true;
        }
        return f.getDurationMinutes() != null && f.getDurationMinutes() <= maxDuration;
    }

    private boolean filterByPriceRange(FlightVO f, BigDecimal min, BigDecimal max, String cabinClass) {
        if (min == null && max == null) {
            return true;
        }
        BigDecimal price = getCabinPrice(f, cabinClass);
        if (price == null) {
            return false;
        }

        if (min != null && price.compareTo(min) < 0) {
            return false;
        }
        if (max != null && price.compareTo(max) > 0) {
            return false;
        }
        return true;
    }

    private BigDecimal getCabinPrice(FlightVO f, String cabinClass) {
        if (cabinClass == null || cabinClass.isBlank() || "ECONOMY".equalsIgnoreCase(cabinClass)) {
            return f.getEconomyPrice();
        }
        if ("BUSINESS".equalsIgnoreCase(cabinClass)) {
            return f.getBusinessPrice();
        }
        if ("FIRST".equalsIgnoreCase(cabinClass)) {
            return f.getFirstPrice();
        }
        return f.getEconomyPrice();
    }

    private boolean filterByDirect(FlightVO f, Boolean isDirect) {
        if (isDirect == null) {
            return true;
        }
        return isDirect.equals(f.getIsDirect());
    }

    private boolean filterByMinLuggage(FlightVO f, Integer minLuggage) {
        if (minLuggage == null) {
            return true;
        }
        return f.getLuggageAllowance() != null && f.getLuggageAllowance() >= minLuggage;
    }
}
