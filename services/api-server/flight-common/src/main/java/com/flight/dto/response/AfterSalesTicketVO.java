package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Admin after-sales ticket (refund / change) list item.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AfterSalesTicketVO {

    private Long id;
    private Long orderId;
    private String orderNo;

    private Long applicantUserId;
    private String applicantUsername;
    private String applicantEmail;
    private String applicantPhone;

    /** REFUND or CHANGE */
    private String type;

    /** PENDING / APPROVED / REJECTED */
    private String status;

    private LocalDateTime applicationTime;

    /** Processing result / admin remark, mapped from {@code change_refunds.reason}. */
    private String remark;

    private BigDecimal originalAmount;
    private BigDecimal fee;
    private BigDecimal refundAmount;
}
