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
public class UserBehaviorVO {
    private Long userId;
    private String username;
    private String memberLevel;
    private Boolean enabled;
    /** 订单总数 */
    private int orderCount;
    /** 已支付订单数 */
    private int paidOrderCount;
    /** 累计消费金额 */
    private BigDecimal totalSpend;
    /** 最近下单时间 */
    private LocalDateTime lastOrderTime;
    /** 里程数 */
    private Long miles;
}
