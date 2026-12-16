package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Missing route sample item for route coverage statistics.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MissingRouteVO {
    private String dep;
    private String arr;
    private int recordCount;
}
