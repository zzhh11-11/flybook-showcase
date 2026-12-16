package com.flight.dto.response;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
public class ItineraryVO {
    private List<FlightVO> segments;
    private int totalDurationMinutes;
    private int connectionMinutes;
    private BigDecimal totalPrice;
    private String departureCity;
    private String arrivalCity;
    private String departureTime;
    private String arrivalTime;
    private String transitCity;
    private String transitAirport;

    @SuppressWarnings("checkstyle:ParameterNumber")
    public ItineraryVO(List<FlightVO> segments, int totalDurationMinutes, int connectionMinutes,
                       BigDecimal totalPrice, String departureCity, String arrivalCity,
                       String departureTime, String arrivalTime, String transitCity,
                       String transitAirport) {
        setSegments(segments);
        this.totalDurationMinutes = totalDurationMinutes;
        this.connectionMinutes = connectionMinutes;
        this.totalPrice = totalPrice;
        this.departureCity = departureCity;
        this.arrivalCity = arrivalCity;
        this.departureTime = departureTime;
        this.arrivalTime = arrivalTime;
        this.transitCity = transitCity;
        this.transitAirport = transitAirport;
    }

    public List<FlightVO> getSegments() {
        return segments != null ? Collections.unmodifiableList(segments) : null;
    }

    public void setSegments(List<FlightVO> segments) {
        this.segments = segments != null ? new ArrayList<>(segments) : null;
    }
}