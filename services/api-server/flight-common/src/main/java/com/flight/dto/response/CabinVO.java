package com.flight.dto.response;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class CabinVO {
    private Long id;
    private Long flightId;
    private String name;
    private BigDecimal priceMultiplier;
}
