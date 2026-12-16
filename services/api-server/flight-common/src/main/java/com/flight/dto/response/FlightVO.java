package com.flight.dto.response;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class FlightVO {
    private Long id;
    private String flightNo;
    private String airlineCode;
    private String airlineName;
    private String departureAirportCode;
    private String departureAirportName;
    private String departureCity;
    private String arrivalAirportCode;
    private String arrivalAirportName;
    private String arrivalCity;
    private LocalDateTime departureTime;
    private LocalDateTime arrivalTime;
    private Integer durationMinutes;
    private String status;
    private BigDecimal punctualityRate;
    private Boolean isDirect;
    private Integer luggageAllowance;
    private String aircraftType;
    private BigDecimal economyPrice;
    private BigDecimal businessPrice;
    private BigDecimal firstPrice;
    private Integer economySeats;
    private Integer businessSeats;
    private Integer firstSeats;
}
