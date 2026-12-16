package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 售后 SLA 统计（enhance-after-sales-audit-v2）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AfterSalesSlaVO {

    /** 2 小时内待审核工单数 */
    private long within2h;

    /** 2-24 小时待审核工单数 */
    private long between2to24h;

    /** 超过 24 小时待审核工单数 */
    private long over24h;

    /** 超时工单列表（按等待时长倒序，最多 20 条） */
    private List<TimeoutTicket> timeoutTickets;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TimeoutTicket {
        private Long id;
        private String orderNo;
        private String passengerName;
        private LocalDateTime createdAt;
        /** 已等待分钟数 */
        private long waitMinutes;
        /** REFUND or CHANGE */
        private String type;
    }
}
