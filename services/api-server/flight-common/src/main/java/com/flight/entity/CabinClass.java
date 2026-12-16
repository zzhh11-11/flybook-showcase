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
@TableName("cabin_classes")
public class CabinClass {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long flightId;
    private String name;
    private BigDecimal priceMultiplier;
    private LocalDateTime createdAt;
}
