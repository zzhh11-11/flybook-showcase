package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * Route coverage trend for the last N days.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CoverageTrendVO {
    private List<String> dates;
    private List<BigDecimal> coverageRates;
    private List<Integer> newlyCovered;
}
