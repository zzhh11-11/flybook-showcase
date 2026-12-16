package com.flight.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 航班座位预聚合表（flight_seat_summary）。
 *
 * <p>消除搜索时对 27M 行 seats 表的批量扫描，改为单行主键查询。
 * 主键为 (flight_id, cabin_class_id) 复合主键。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("flight_seat_summary")
public class FlightSeatSummary {
    private Long flightId;
    private Long cabinClassId;
    private Integer totalSeats;
    private Integer availableSeats;
    private Integer lockedSeats;
    private Integer soldSeats;
    /** 该舱位最低票价（搜索展示用） */
    private BigDecimal minPrice;
    private Integer version;
    private LocalDateTime updatedAt;
}
