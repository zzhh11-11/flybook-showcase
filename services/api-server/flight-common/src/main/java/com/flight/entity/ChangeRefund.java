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
@TableName("change_refunds")
public class ChangeRefund {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orderId;
    private String type;
    private BigDecimal originalAmount;
    private BigDecimal fee;
    private BigDecimal refundAmount;
    private Long newOrderId;
    private String reason;
    private String status;
    private LocalDateTime createdAt;
}
