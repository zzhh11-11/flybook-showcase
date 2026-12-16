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
public class UserGrowthTrendVO {
    private List<Item> items;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Item {
        /** 日期，格式 yyyy-MM-dd */
        private String date;
        /** 当日新增用户数 */
        private int newCount;
        /** 截止该日的累计用户总数 */
        private long cumulativeTotal;
    }
}
