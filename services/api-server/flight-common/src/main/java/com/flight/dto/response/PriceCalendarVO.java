package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class PriceCalendarVO {
    private LocalDate date;
    private BigDecimal minPrice;
    private String cabinClass;      // 最低价对应的舱位
    private int availableFlights;   // 该日航班数
}
