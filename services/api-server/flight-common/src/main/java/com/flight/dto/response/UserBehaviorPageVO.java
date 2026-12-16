package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserBehaviorPageVO {
    private List<UserBehaviorVO> records;
    private long total;
    private int size;
    private int current;
}
