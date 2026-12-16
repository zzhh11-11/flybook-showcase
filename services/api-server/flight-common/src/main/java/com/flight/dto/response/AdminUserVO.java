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
public class AdminUserVO {
    private Long id;
    private String username;
    private String email;
    private String phone;
    private String role;
    private Boolean enabled;
    private String memberLevel;
    private LocalDateTime createdAt;
}