package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BatchUpdateUserStatusResultVO {
    private int successCount;
    private int skippedCount;
    private List<Long> skippedIds;
    private Map<Long, String> skippedReasons;
}
