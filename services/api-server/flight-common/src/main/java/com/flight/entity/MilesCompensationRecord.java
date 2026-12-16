package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款里程扣减补偿记录实体。
 *
 * <p>当退款成功后里程扣减失败时，写入此表由定时任务重试，
 * 确保最终一致性。最多重试 3 次，超过后标记为 FAILED。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("miles_compensation_record")
public class MilesCompensationRecord {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orderId;
    private Long userId;
    /** 需扣减的里程金额（订单原始支付金额） */
    private BigDecimal miles;
    /** 状态：PENDING / SUCCESS / FAILED */
    private String status;
    private Integer retryCount;
    private String errorMsg;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
