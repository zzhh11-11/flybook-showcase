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
public class TransitV2ResultVO {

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
    private BigDecimal directPrice;
    private BigDecimal priceDifference;
    private Boolean isCheaperThanDirect;
    private Boolean hasDirectFlight;
    private LuggageInfoVO luggageInfo;

    @SuppressWarnings("checkstyle:ParameterNumber")
    public TransitV2ResultVO(List<FlightVO> segments, int totalDurationMinutes, int connectionMinutes,
                             BigDecimal totalPrice, String departureCity, String arrivalCity,
                             String departureTime, String arrivalTime, String transitCity,
                             String transitAirport, BigDecimal directPrice, BigDecimal priceDifference,
                             Boolean isCheaperThanDirect, Boolean hasDirectFlight, LuggageInfoVO luggageInfo) {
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
        this.directPrice = directPrice;
        this.priceDifference = priceDifference;
        this.isCheaperThanDirect = isCheaperThanDirect;
        this.hasDirectFlight = hasDirectFlight;
        setLuggageInfo(luggageInfo);
    }

    public List<FlightVO> getSegments() {
        return segments != null ? Collections.unmodifiableList(segments) : null;
    }

    public void setSegments(List<FlightVO> segments) {
        this.segments = segments != null ? new ArrayList<>(segments) : null;
    }

    public LuggageInfoVO getLuggageInfo() {
        if (luggageInfo == null) {
            return null;
        }
        return new LuggageInfoVO(luggageInfo.isThroughCheck(),
                luggageInfo.getReason(), luggageInfo.getType());
    }

    public void setLuggageInfo(LuggageInfoVO luggageInfo) {
        if (luggageInfo == null) {
            this.luggageInfo = null;
        } else {
            this.luggageInfo = new LuggageInfoVO(luggageInfo.isThroughCheck(),
                    luggageInfo.getReason(), luggageInfo.getType());
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class LuggageInfoVO {
        private boolean throughCheck;
        private String reason;
        private String type;

        public LuggageInfoVO(boolean throughCheck, String reason, String type) {
            this.throughCheck = throughCheck;
            this.reason = reason;
            this.type = type;
        }
    }
}