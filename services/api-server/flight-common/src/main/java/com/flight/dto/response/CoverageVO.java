package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * Route coverage statistics for admin flight operations.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CoverageVO {
    private int targetRoutes;
    private int coveredRoutes;
    private BigDecimal coveragePct;
    private List<MissingRouteVO> missingSample;
    private int generatedToday;
    private int newlyCoveredToday;

    /** 昨日生成航班数（用于趋势对比） */
    private Integer generatedYesterday;

    /** 昨日新增覆盖航线数（用于趋势对比） */
    private Integer newlyCoveredYesterday;

    /** 昨日覆盖率（0-100，用于趋势对比） */
    private BigDecimal coveragePctYesterday;
}
