package com.flight.dto.request;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

@Getter
@Setter
public class FilterRequest {
    private static final String[] EMPTY_ARRAY = new String[0];

    @Pattern(regexp = "^([01]?[0-9]|2[0-3]):[0-5][0-9]$", message = "出发时间开始格式必须为HH:mm")
    private String departureStart;

    @Pattern(regexp = "^([01]?[0-9]|2[0-3]):[0-5][0-9]$", message = "出发时间结束格式必须为HH:mm")
    private String departureEnd;

    @Positive(message = "最大飞行时长必须为正数")
    private Integer maxDuration;

    @PositiveOrZero(message = "最低价格不能为负")
    private BigDecimal priceMin;

    @PositiveOrZero(message = "最高价格不能为负")
    private BigDecimal priceMax;

    private Boolean isDirect;

    @PositiveOrZero(message = "最低行李额不能为负")
    private Integer minLuggage;

    @Pattern(regexp = "^(ECONOMY|BUSINESS|FIRST)?$", message = "舱位类型必须是 ECONOMY、BUSINESS 或 FIRST")
    private String cabinClass;

    @Setter(AccessLevel.NONE)
    private String[] airlines;

    public String[] getAirlines() {
        return airlines != null ? airlines.clone() : EMPTY_ARRAY;
    }

    public void setAirlines(String[] airlines) {
        this.airlines = airlines != null ? airlines.clone() : null;
    }
}