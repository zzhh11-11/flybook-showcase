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
@TableName("coupons")
public class Coupon {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String code;
    private String name;
    /** FIXED | PERCENT */
    private String type;
    /** 固定金额或百分比数值 */
    private BigDecimal value;
    private BigDecimal minAmount;
    private LocalDateTime validFrom;
    private LocalDateTime validTo;
    /** 适用航线如 PEK-SHA,PEK-CAN，NULL=全航线 */
    private String applicableRoutes;
    private Integer totalCount;
    private Integer issuedCount;
    /** ACTIVE | EXPIRED | DISABLED */
    private String status;
    private LocalDateTime createdAt;
}
