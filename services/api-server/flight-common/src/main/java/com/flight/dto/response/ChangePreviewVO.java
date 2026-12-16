package com.flight.dto.response;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class ChangePreviewVO {
    private BigDecimal originalPrice;    // 原订单价格
    private BigDecimal newPrice;         // 新座位价格
    private BigDecimal priceDiff;        // 价差（newPrice - originalPrice）
    private BigDecimal changeFee;        // 改签费
    private BigDecimal totalPayable;     // 应付金额（>0 时用户需支付）
    private BigDecimal totalRefundable;  // 应退金额（>0 时退给用户）
}
