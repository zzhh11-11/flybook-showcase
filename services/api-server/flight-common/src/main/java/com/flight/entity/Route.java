package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 航线管理实体（routes 表，V67 建立）。
 *
 * <p>routes 表是"哪些航线应该有航班"的唯一权威源：preloader、coverage-fill、
 * 启动预载、搜索按需生成与 ml_seed_db 生成脚本统一读取 enabled=1 的航线。</p>
 *
 * <p>from/to 使用 IATA 三字码而非 airports 外键——消费方
 * （route_master CSV、HMM 路线 key）均以 "DEP-ARR" 三字码为语言。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("routes")
public class Route {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String fromCode;
    private String toCode;
    private Boolean enabled;
    private Integer dailyMinFlights;
    private Integer priority;
    private String source;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
