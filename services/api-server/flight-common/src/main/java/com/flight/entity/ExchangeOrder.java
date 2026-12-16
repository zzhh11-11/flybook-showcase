package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 兑换订单实体。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("exchange_order")
public class ExchangeOrder {

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 兑换订单号 */
    private String orderNo;
    private Long userId;
    private Long itemId;
    private Integer quantity;
    /** 消耗里程 */
    private Integer milesCost;
    /** 状态: SUCCESS/FAILED */
    private String status;
    private String address;
    /** 幂等键 */
    private String idempotentKey;
    private LocalDateTime createdAt;
}
