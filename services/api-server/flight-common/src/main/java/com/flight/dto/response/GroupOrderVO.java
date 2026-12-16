package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupOrderVO {
    private Long id;
    private String orderNo;
    private String passengerName;
    private String status;
    private BigDecimal price;
    /** ISO 格式字符串 */
    private String createdAt;
}
