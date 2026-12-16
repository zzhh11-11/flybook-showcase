package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 售后工单详情（聚合工单/订单/用户/时间轴/操作日志五段）。
 * enhance-after-sales-audit-v2 spec.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AfterSalesDetailVO {

    private Ticket ticket;
    private OrderBrief order;
    private UserBrief user;
    /** 订单状态流转时间轴（复用 enhance-order-detail-v2 的 OrderTimelineVO 包装类型） */
    private OrderTimelineVO timeline;
    /** 订单关联操作日志 */
    private List<OrderLogVO> logs;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Ticket {
        /** REFUND or CHANGE */
        private String type;
        /** PENDING / APPROVED / REJECTED */
        private String status;
        private String reason;
        private BigDecimal originalAmount;
        private BigDecimal fee;
        private BigDecimal refundAmount;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;
        private Long orderId;
        private String orderNo;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OrderBrief {
        private Long id;
        private String orderNo;
        private String passengerName;
        private String flightNo;
        /** 航线，格式：DEP-ARR */
        private String route;
        private String status;
        private BigDecimal price;
        private LocalDateTime createdAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UserBrief {
        private Long id;
        private String username;
        private String email;
        /** 脱敏后的手机号 */
        private String phoneMasked;
    }
}
