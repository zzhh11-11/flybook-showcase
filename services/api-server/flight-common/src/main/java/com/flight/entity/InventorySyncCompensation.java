package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 库存同步补偿记录实体。
 *
 * <p>当支付成功后的库存同步事件处理失败时，写入此表由定时任务重试，
 * 确保最终一致性。最多重试 3 次，超过后标记为 FAILED。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("inventory_sync_compensation")
public class InventorySyncCompensation {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orderId;
    private Long flightId;
    private Long seatId;
    /** 状态：PENDING / SUCCESS / FAILED */
    private String status;
    private Integer retryCount;
    private String errorMsg;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
