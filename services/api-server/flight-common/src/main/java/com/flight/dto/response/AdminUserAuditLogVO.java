package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
public class AdminUserAuditLogVO {
    private Long id;
    private String action;
    private String targetType;
    private String detail;
    private LocalDateTime createdAt;
}