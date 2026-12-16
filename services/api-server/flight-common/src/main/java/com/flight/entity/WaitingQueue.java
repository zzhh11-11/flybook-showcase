package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("waiting_queue")
public class WaitingQueue {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long flightId;
    private Long userId;
    private Long cabinClassId;
    private String status;
    private Integer position;
    private LocalDateTime createdAt;
    private LocalDateTime notifiedAt;
    private LocalDateTime expireAt;
    /** 候补用户预留座位 ID（NOTIFIED 时锁定），null 表示无预留（旧数据兼容） */
    private Long reservedSeatId;
    /**
     * 预留座位号（瞬态字段，非数据库列，由 Service 层从 seat 表补充查询赋值）
     */
    @TableField(exist = false)
    private String reservedSeatNo;
    /** 用户自定义通知确认窗口（分钟），由 V8.0 的 ConcurrentHashMap 持久化迁移而来 */
    private Integer notifyTimeoutMinutes;
}
