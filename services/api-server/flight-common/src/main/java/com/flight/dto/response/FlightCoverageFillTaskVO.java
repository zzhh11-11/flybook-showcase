package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Coverage fill task status for the daily missing-route backfill job.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FlightCoverageFillTaskVO {

    private String taskId;
    private String status;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private int totalRoutesToProcess;
    private int processedRoutes;
    private int generatedFlights;
    private int failedRoutes;

    /**
     * Volatile cancellation flag set by {@code cancelTask}. Not serialized to JSON.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private volatile boolean cancelled;

    @Builder.Default
    private List<String> errors = new ArrayList<>();
}
