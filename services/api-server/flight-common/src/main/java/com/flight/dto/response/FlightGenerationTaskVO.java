package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Flight batch generation task status.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FlightGenerationTaskVO {

    private String taskId;
    private String status;
    private int total;
    private int processed;
    private int succeeded;
    private int failed;
    private LocalDateTime createdAt;
    private LocalDateTime completedAt;

    @Builder.Default
    private List<String> errors = new ArrayList<>();

    private String route;
}
