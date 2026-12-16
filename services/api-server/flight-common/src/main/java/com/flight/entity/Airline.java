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
@TableName("airlines")
public class Airline {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String code;
    private String name;
    private String logoUrl;
    private LocalDateTime createdAt;
}
