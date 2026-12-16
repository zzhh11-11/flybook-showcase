package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * Training data quality statistics for route_master.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RouteMasterDataQualityVO {
    private long totalRecords;
    private long uniqueRoutes;
    private long coveredAirports;
    private Map<String, Long> sourceQuality;
    private String lastTrainedAt;
    private Map<String, Object> aiServer;
}
