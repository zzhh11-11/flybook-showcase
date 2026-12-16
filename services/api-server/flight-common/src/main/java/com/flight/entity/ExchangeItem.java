package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 兑换商品实体。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("exchange_item")
public class ExchangeItem {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    /** 所需里程 */
    private Integer milesRequired;
    private Integer stock;
    /** 分类: UPGRADE/LOUNGE/BAGGAGE/PRIORITY */
    private String category;
    private String description;
    private String icon;
    /** 是否上架: 0下架 1上架 */
    private Integer active;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
