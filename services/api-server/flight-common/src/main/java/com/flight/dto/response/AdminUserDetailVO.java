package com.flight.dto.response;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.SuperBuilder;

import java.util.List;

@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
public class AdminUserDetailVO extends AdminUserVO {
    private String realName;
    private String idCard;
    private Integer miles;
    private List<AdminUserOrderVO> recentOrders;
    private List<AdminUserAuditLogVO> recentAuditLogs;
}
