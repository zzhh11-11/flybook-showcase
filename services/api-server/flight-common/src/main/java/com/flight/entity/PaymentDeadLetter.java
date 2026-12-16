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
@TableName("payment_dead_letter")
public class PaymentDeadLetter {

    public static final String REASON_AMOUNT_MISMATCH = "AMOUNT_MISMATCH";
    public static final String REASON_RECORD_NOT_FOUND = "RECORD_NOT_FOUND";
    public static final String REASON_SIGN_VERIFY_FAILED = "SIGN_VERIFY_FAILED";
    public static final String REASON_STUCK_PROCESSING = "STUCK_PROCESSING";

    @TableId(type = IdType.AUTO)
    private Long id;
    private String outTradeNo;
    private String channel;
    /** 原始回调参数 JSON 字符串 */
    private String rawParams;
    private String failureReason;
    private BigDecimal callbackAmount;
    private BigDecimal recordAmount;
    private Integer replayCount;
    private String replayStatus;
    private String replayError;
    private LocalDateTime replayedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
