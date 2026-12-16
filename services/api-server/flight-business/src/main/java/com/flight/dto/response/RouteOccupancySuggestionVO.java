package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 航线客座率调整建议 VO（建议器输出，实时计算不持久化）。
 *
 * <p>规则（窗口内已起飞航班、排除 CANCELLED、样本 ≥3）：</p>
 * <ul>
 *   <li>客座率 ≥ 95 → NEAR_FULL（售罄风险提示，无动作）</li>
 *   <li>客座率 ≥ 85 → UPSELL（建议加密：daily_min_flights 调高，建议值有封顶与下限保护）</li>
 *   <li>客座率 ≤ 30 → REDUCE（降频或停用双选项）</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RouteOccupancySuggestionVO {

    private Long routeId;
    private String fromCode;
    private String toCode;
    /** UPSELL / REDUCE / NEAR_FULL */
    private String type;
    /** 窗口客座率（百分比 2 位） */
    private BigDecimal occupancy;
    /** 窗口内日均航班数（2 位） */
    private BigDecimal avgDailyFlights;
    /** 当前生效的每日最少航班数 */
    private Integer currentEffectiveMin;
    /** 建议值（仅 UPSELL 的 SET_DAILY_MIN 动作） */
    private Integer suggestedValue;
    /** 建议理由（含数字，展示用） */
    private String reason;
    /** 可执行动作 */
    private List<ActionItem> actions;

    /** 可执行动作项。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ActionItem {
        /** SET_DAILY_MIN / DISABLE */
        private String action;
        /** SET_DAILY_MIN 时的目标值；DISABLE 为 null */
        private Integer value;
        /** 动作展示文案（i18n key 由前端处理，这里给默认中文） */
        private String label;
    }
}
