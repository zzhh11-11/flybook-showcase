package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("flight_inventory_segments")
public class FlightInventorySegment {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long flightId;
    private Long cabinClassId;
    private String segmentNo;       // FRONT / BACK
    private Integer totalSeats;
    private Integer availableSeats;
    @Version
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
