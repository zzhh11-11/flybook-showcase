package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("airports")
public class Airport {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String code;
    private String name;
    private String city;

    /** Not in DB schema — populated by OpenFlights loader at runtime. */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private Double latitude;
    /** Not in DB schema — populated by OpenFlights loader at runtime. */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private Double longitude;

    private LocalDateTime createdAt;
}
