package com.flight.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("flights")
public class Flight {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String flightNo;
    private Long airlineId;
    private Long departureAirportId;
    private Long arrivalAirportId;
    private LocalDateTime departureTime;
    private LocalDateTime arrivalTime;
    private Integer durationMinutes;
    private String status;
    private BigDecimal punctualityRate;
    private String aircraftType;
    private Boolean isDirect;
    private Integer luggageAllowance;
    private LocalDateTime createdAt;
    private Boolean isArchived;
    private String dataSource;
    /** 出发日期（数据库 GENERATED 列，由 departure_time 自动计算，应用层不参与 INSERT/UPDATE） */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDate depDate;
}
