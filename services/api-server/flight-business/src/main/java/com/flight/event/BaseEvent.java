package com.flight.event;

import lombok.Getter;

import java.time.LocalDateTime;
import java.util.UUID;

@Getter
public abstract class BaseEvent {
    private final String eventId;
    private final LocalDateTime timestamp;
    private final Long userId;

    public BaseEvent(Long userId) {
        this.eventId = UUID.randomUUID().toString().replace("-", "");
        this.timestamp = LocalDateTime.now();
        this.userId = userId;
    }
}
