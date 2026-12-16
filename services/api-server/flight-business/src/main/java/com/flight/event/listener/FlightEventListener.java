package com.flight.event.listener;

import com.flight.event.FlightStatusChangedEvent;
import com.flight.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class FlightEventListener {

    private final NotificationService notificationService;

    @Async("eventExecutor")
    @EventListener
    public void handleFlightStatusChanged(FlightStatusChangedEvent event) {
        log.info("Event: FlightStatusChanged [{}] {}: {} -> {}",
                event.getEventId(), event.getFlightNo(), event.getOldStatus(), event.getNewStatus());

        // 通知受影响用户
        try {
            notificationService.notifyFlightStatusChange(
                    event.getFlightId(), event.getFlightNo(),
                    event.getOldStatus(), event.getNewStatus());
        } catch (Exception e) {
            log.warn("Failed to send flight status notification: {}", e.getMessage());
        }
    }
}