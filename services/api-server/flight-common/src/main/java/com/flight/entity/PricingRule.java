package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 航线动态定价规则实体（pricing_rules 表，V68 建立）。
 *
 * <p>规则在航班生成时刻作用于基准价：按航线（from/to 可空通配，均空=全局）
 * 与日期窗口匹配，命中后以 (1 + adjustPercent/100) 连乘叠加（priority 升序）。
 * 语义与 routes 表的 enabled 一致——只影响新生成航班，已有航班与已售订单
 * 价格不变（价格生成时固化）。</p>
 *
 * <p>fail-open：规则不可用（表缺失/DB 抖动/系数非法）时退化为不加价，
 * 不阻断航班生成。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("pricing_rules")
public class PricingRule {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String fromCode;
    private String toCode;
    private String cabinClass;
    private BigDecimal adjustPercent;
    private LocalDate startDate;
    private LocalDate endDate;
    private Integer priority;
    private Boolean enabled;
    private String remark;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
