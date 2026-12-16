package com.flight.dto.response;

import java.math.BigDecimal;
import java.util.List;

/**
 * 定价规则试算（dry-run）返回 VO。
 *
 * <p>给定航线+日期（可选时段/航司/机型），对比无规则价与规则叠加后价，
 * 并列出命中的规则明细——管理员在配置规则后、航班生成前即可预览确切效果
 * （含 5 元取整与 100 元下限），避免"配完不知道实际价格"。</p>
 *
 * @param priceBefore  无规则价格（5 元取整后）
 * @param priceAfter   规则叠加后价格（5 元取整后）
 * @param ruleFactor   叠乘系数（如 1.15，= ∏(1+adjust/100)）
 * @param matchedRules 命中规则明细（priority 升序）
 */
public record PricePreviewVO(
        BigDecimal priceBefore,
        BigDecimal priceAfter,
        double ruleFactor,
        List<MatchedRuleVO> matchedRules) {

    /** 命中规则明细。 */
    public record MatchedRuleVO(Long id, String name, BigDecimal adjustPercent, Integer priority) {
    }
}
