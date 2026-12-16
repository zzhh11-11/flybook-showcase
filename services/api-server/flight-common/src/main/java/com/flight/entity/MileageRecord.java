package com.flight.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 里程明细记录实体。
 *
 * <p>每次里程变动（EARN/REDEEM/EXPIRE）都会写入一条记录，
 * 用于会员中心的里程明细查询与年度统计。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("mileage_record")
public class MileageRecord {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** 变动类型: EARN/REDEEM/EXPIRE */
    private String type;
    /** 变动里程数（正数，类型由 type 区分） */
    private Integer miles;
    /** 变动后余额 */
    private Integer balanceAfter;
    private String description;
    private String orderNo;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
