package com.flight.event;

import lombok.Getter;

@Getter
public class FlightStatusChangedEvent extends BaseEvent {
    private final Long flightId;
    private final String flightNo;
    private final String oldStatus;
    private final String newStatus;

    public FlightStatusChangedEvent(Long userId, Long flightId, String flightNo, String oldStatus, String newStatus) {
        super(userId);
        this.flightId = flightId;
        this.flightNo = flightNo;
        this.oldStatus = oldStatus;
        this.newStatus = newStatus;
    }
}
