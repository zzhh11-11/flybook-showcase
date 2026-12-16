package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("payment_records")
public class PaymentRecord {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orderId;
    private Long userId;
    private BigDecimal amount;
    private String channel;
    private String status;
    /**
     * 本地预生成交易号,发起支付/退款时由 generateTransactionNo() 生成,
     * 贯穿全生命周期不变,用于本地追溯。已建唯一索引防重复发起。
     */
    private String transactionNo;
    private String channelOrderId;

    // ----- New fields for enhanced payment engine -----
    /**
     * 商户订单号(ORD + orderNo),作为与支付网关交互的幂等键,
     * 用于所有查询、退款、对账操作。已建唯一索引。
     */
    private String outTradeNo;
    /**
     * 网关真实交易号(支付宝 trade_no / 微信 transaction_id),
     * 初始为 null,在回调成功或对账查询成功时回填。
     */
    private String gatewayTxnId;
    /** Raw status string from gateway callback */
    private String notifyStatus;
    /** Payer identifier (e.g., Alipay buyer_id, WeChat openid) */
    private String buyerId;

    private LocalDateTime paidAt;
    private LocalDateTime refundedAt;
    /** 对账重试次数,达到 maxRetry 后写死信 */
    private Integer reconcileRetryCount;
    private LocalDateTime createdAt;
}
