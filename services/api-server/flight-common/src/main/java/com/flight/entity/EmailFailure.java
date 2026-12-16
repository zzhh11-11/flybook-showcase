package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Records email delivery failures for manual retry and monitoring.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("email_failures")
public class EmailFailure {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String recipient;

    private String subject;

    private String content;

    private String provider;

    private String errorMessage;

    private Integer retryCount;

    private String status;

    private LocalDateTime createdAt;

    private LocalDateTime lastRetryAt;
}
