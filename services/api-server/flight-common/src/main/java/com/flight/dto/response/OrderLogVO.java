package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderLogVO {
    private Long id;
    private String action;
    private String username;
    private String detail;
    private String beforeValue;
    private String afterValue;
    private String ipAddress;
    /** ISO 格式字符串 */
    private String createdAt;
}
