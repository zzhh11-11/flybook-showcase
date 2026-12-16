package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AbnormalOrderVO {
    /** 订单 ID */
    private Long id;
    /** 订单号 */
    private String orderNo;
    /** 用户 ID */
    private Long userId;
    /** 用户名 */
    private String username;
    /** 航班号 */
    private String flightNo;
    /** 订单金额 */
    private BigDecimal price;
    /** 订单状态 */
    private String status;
    /** 创建时间 */
    private LocalDateTime createdAt;
    /** 异常类型：LONG_PENDING / HIGH_AMOUNT */
    private String abnormalType;
    /** 异常描述 */
    private String abnormalDesc;
}
