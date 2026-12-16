package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 航班已售座位汇总 VO。
 * <p>
 * 替代原 {@code List<Map<String, Object>>} 单元素包装结构，与其他 admin 端点风格对齐。
 * 字段：flightId / totalSold / totalSeats / seats 明细列表。
 * </p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SoldSeatSummaryVO {
    private Long flightId;
    private int totalSold;
    private int totalSeats;
    private List<SoldSeatVO> seats;
}
