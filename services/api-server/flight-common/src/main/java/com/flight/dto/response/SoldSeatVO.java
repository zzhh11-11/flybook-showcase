package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 已售座位明细 VO（用于 {@link SoldSeatSummaryVO#seats} 列表元素）。
 * <p>
 * 与原 {@code Map<String, Object>} 结构对齐：
 * seatId / seatNo / cabinClass / price / buyerName / orderNo。
 * </p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SoldSeatVO {
    private Long seatId;
    private String seatNo;
    private String cabinClass;
    private BigDecimal price;
    private String buyerName;
    private String orderNo;
}
