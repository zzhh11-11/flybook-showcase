package com.flight.config;

import com.flight.service.FlightSearchSyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Actuator endpoint for manual Elasticsearch full synchronization.
 *
 * <p>Path: {@code POST /actuator/elasticsearch/sync}</p>
 *
 * <p>The actual sync runs asynchronously so the HTTP response returns
 * immediately while the potentially long full sync proceeds in the
 * background.</p>
 */
@Slf4j
@Component
@Endpoint(id = "elasticsearch")
@RequiredArgsConstructor
public class ElasticsearchSyncEndpoint {

    private final FlightSearchSyncService syncService;

    /**
     * Triggers a full ES sync asynchronously.
     *
     * @return status map with accepted flag and message
     */
    @WriteOperation
    public Map<String, Object> sync() {
        doSyncAsync();
        return Map.of(
                "accepted", true,
                "message", "Full ES sync started asynchronously"
        );
    }

    @Async("eventExecutor")
    public void doSyncAsync() {
        try {
            log.info("Actuator triggered full ES sync started");
            syncService.fullSync();
            log.info("Actuator triggered full ES sync completed");
        } catch (Exception e) {
            log.error("Actuator triggered full ES sync failed", e);
        }
    }
}