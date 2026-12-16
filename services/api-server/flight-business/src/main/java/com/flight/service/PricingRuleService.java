package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flight.dto.request.PricingRuleRequest;
import com.flight.entity.Airport;
import com.flight.entity.PricingRule;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.PricingRuleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/**
 * 定价规则服务（pricing_rules 表，V68 建立）。
 *
 * <p>提供管理端分页 CRUD 与定价引擎消费接口：</p>
 * <ul>
 *   <li>{@link #listEnabledRules()}（@Cacheable）——启用规则全集，供
 *       PricingService 在航班生成时刻查询；写操作即时 evict。</li>
 *   <li>{@link #matchedRules(String, String, LocalDate)}——from/to 通配匹配
 *       （均 NULL=全局，单边 NULL=该端任意）+ 日期窗口（含边界，NULL=长期）。</li>
 *   <li>{@link #combinedFactor(String, String, LocalDate)}——命中规则按
 *       priority 升序连乘 (1+adjust/100)；非有限或 ≤0 钳回 1.0（fail-open）。</li>
 * </ul>
 *
 * <p><b>fail-open 设计</b>：{@link #listEnabledRules()} 查表失败（表缺失/DB 抖动）
 * 返回空列表——规则是锦上添花，它不可用时航班生成照常运行、价格不加调整。</p>
 *
 * <p>试算（preview）不在本服务：PricingService 依赖本服务，若本服务反向依赖
 * PricingService 会形成循环依赖，故 preview 由 PricingService 提供并被
 * AdminController 直接调用。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PricingRuleService {

    private final PricingRuleMapper pricingRuleMapper;
    private final AirportMapper airportMapper;

    private static final int MAX_PAGE_SIZE = 200;
    private static final BigDecimal ADJUST_LIMIT = new BigDecimal("50.00");

    // ==================================================================
    // 管理端查询
    // ==================================================================

    /**
     * 分页规则列表。筛选：keyword(name 模糊)、fromCode/toCode 精确、enabled。
     * 排序：priority 升序 → id 升序（与叠乘顺序一致，便于理解叠加链）。
     */
    @Transactional(readOnly = true)
    public Page<PricingRule> listRules(String keyword, String fromCode, String toCode,
                                       Boolean enabled, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        LambdaQueryWrapper<PricingRule> wrapper = new LambdaQueryWrapper<PricingRule>()
                .orderByAsc(PricingRule::getPriority)
                .orderByAsc(PricingRule::getId);

        if (keyword != null && !keyword.isBlank()) {
            wrapper.like(PricingRule::getName, keyword.trim());
        }
        if (fromCode != null && !fromCode.isBlank()) {
            wrapper.eq(PricingRule::getFromCode, fromCode.trim().toUpperCase(Locale.ROOT));
        }
        if (toCode != null && !toCode.isBlank()) {
            wrapper.eq(PricingRule::getToCode, toCode.trim().toUpperCase(Locale.ROOT));
        }
        if (enabled != null) {
            wrapper.eq(PricingRule::getEnabled, enabled);
        }

        return pricingRuleMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
    }

    // ==================================================================
    // 定价引擎消费接口（PricingService 在生成时刻调用）
    // ==================================================================

    /**
     * 全部启用规则，按 priority 升序。
     *
     * <p>结果经 Caffeine 缓存（enabledPricingRules），管理端写操作即时失效。
     * <b>fail-open</b>：查表异常（含测试环境无此表）时返回空列表并 warn，
     * 不向上抛——规则不可用退化为不加价，绝不阻断航班生成。</p>
     */
    @Transactional(readOnly = true)
    @Cacheable(value = "enabledPricingRules", key = "'all'")
    public List<PricingRule> listEnabledRules() {
        try {
            return pricingRuleMapper.selectList(
                    new LambdaQueryWrapper<PricingRule>()
                            .eq(PricingRule::getEnabled, true)
                            .orderByAsc(PricingRule::getPriority)
                            .orderByAsc(PricingRule::getId));
        } catch (RuntimeException e) {
            log.warn("Failed to load pricing rules (fail-open, no adjustment applied): {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 匹配指定航线与日期的启用规则（内存过滤，输入 code 大小写归一）。
     *
     * <p>匹配语义：from/to 为 null = 通配；日期窗口含边界，null = 长期。
     * 返回保持 priority 升序（即叠乘顺序）。</p>
     */
    public List<PricingRule> matchedRules(String from, String to, LocalDate date) {
        if (from == null || to == null || date == null) {
            return List.of();
        }
        String fromUpper = from.trim().toUpperCase(Locale.ROOT);
        String toUpper = to.trim().toUpperCase(Locale.ROOT);
        return listEnabledRules().stream()
                .filter(r -> (r.getFromCode() == null || fromUpper.equals(r.getFromCode()))
                        && (r.getToCode() == null || toUpper.equals(r.getToCode()))
                        && (r.getStartDate() == null || !date.isBefore(r.getStartDate()))
                        && (r.getEndDate() == null || !date.isAfter(r.getEndDate())))
                .toList();
    }

    /**
     * 命中规则的叠乘系数：∏(1 + adjustPercent/100)，priority 升序。
     *
     * <p>防护：系数非有限或 ≤0（如脏数据 -100 叠乘出 0 或负数）时记 warn
     * 并返回 1.0——调用方（PricingService）另有第二层钳制。</p>
     */
    public double combinedFactor(String from, String to, LocalDate date) {
        List<PricingRule> matched = matchedRules(from, to, date);
        if (matched.isEmpty()) {
            return 1.0;
        }
        double factor = 1.0;
        for (PricingRule rule : matched) {
            factor *= 1.0 + rule.getAdjustPercent().doubleValue() / 100.0;
        }
        if (!Double.isFinite(factor) || factor <= 0) {
            log.warn("Pricing rule combined factor invalid ({}), clamped to 1.0. rules={}",
                    factor, matched.size());
            return 1.0;
        }
        return factor;
    }

    // ==================================================================
    // 管理端写操作（均即时失效缓存）
    // ==================================================================

    /**
     * 新增规则（全量语义）。校验：from≠to（都提供时）、机场存在性（提供任一码）、
     * adjustPercent ±50 兜底、日期窗口 start ≤ end。code 统一大写。
     */
    @Transactional
    @CacheEvict(value = "enabledPricingRules", allEntries = true)
    public PricingRule create(PricingRuleRequest req) {
        String[] codes = validateAndNormalize(req.fromCode(), req.toCode());
        LocalDate[] window = validateWindow(req.startDate(), req.endDate());
        BigDecimal adjust = normalizeAdjust(req.adjustPercent());

        PricingRule rule = new PricingRule();
        rule.setName(req.name().trim());
        rule.setFromCode(codes[0]);
        rule.setToCode(codes[1]);
        rule.setCabinClass("ALL");
        rule.setAdjustPercent(adjust);
        rule.setStartDate(window[0]);
        rule.setEndDate(window[1]);
        rule.setPriority(req.priority() != null ? req.priority() : 0);
        rule.setEnabled(req.enabled() == null || req.enabled());
        rule.setRemark(req.remark());
        pricingRuleMapper.insert(rule);

        log.info("Pricing rule created: id={}, name={}, {}-{} adjust={}%",
                rule.getId(), rule.getName(), codes[0], codes[1], adjust);
        return rule;
    }

    /**
     * 编辑规则——<b>全量替换</b>：payload 中 fromCode/toCode 为 null 即清除为
     * 全局通配（与 RouteRequest 的 null=不更新语义不同）。
     */
    @Transactional
    @CacheEvict(value = "enabledPricingRules", allEntries = true)
    public PricingRule update(Long id, PricingRuleRequest req) {
        PricingRule rule = requireRule(id);
        String[] codes = validateAndNormalize(req.fromCode(), req.toCode());
        LocalDate[] window = validateWindow(req.startDate(), req.endDate());

        rule.setName(req.name().trim());
        rule.setFromCode(codes[0]);
        rule.setToCode(codes[1]);
        rule.setAdjustPercent(normalizeAdjust(req.adjustPercent()));
        rule.setStartDate(window[0]);
        rule.setEndDate(window[1]);
        if (req.priority() != null) {
            rule.setPriority(req.priority());
        }
        if (req.enabled() != null) {
            rule.setEnabled(req.enabled());
        }
        rule.setRemark(req.remark());
        pricingRuleMapper.updateById(rule);

        log.info("Pricing rule updated: id={}, name={}, {}-{} adjust={}%",
                id, rule.getName(), codes[0], codes[1], rule.getAdjustPercent());
        return rule;
    }

    /** 启停规则（管理页 Switch）。停用仅影响新生成航班定价。 */
    @Transactional
    @CacheEvict(value = "enabledPricingRules", allEntries = true)
    public void updateStatus(Long id, boolean enabled) {
        PricingRule rule = requireRule(id);
        rule.setEnabled(enabled);
        pricingRuleMapper.updateById(rule);
        log.info("Pricing rule status changed: id={}, name={} -> enabled={}",
                id, rule.getName(), enabled);
    }

    /** 调整叠加顺序（管理页行内编辑）。 */
    @Transactional
    @CacheEvict(value = "enabledPricingRules", allEntries = true)
    public void updatePriority(Long id, int priority) {
        PricingRule rule = requireRule(id);
        rule.setPriority(priority);
        pricingRuleMapper.updateById(rule);
        log.info("Pricing rule priority changed: id={}, name={} -> priority={}",
                id, rule.getName(), priority);
    }

    /** 删除规则。 */
    @Transactional
    @CacheEvict(value = "enabledPricingRules", allEntries = true)
    public void delete(Long id) {
        PricingRule rule = requireRule(id);
        pricingRuleMapper.deleteById(id);
        log.info("Pricing rule deleted: id={}, name={}", id, rule.getName());
    }

    // ==================================================================
    // 内部
    // ==================================================================

    private PricingRule requireRule(Long id) {
        PricingRule rule = pricingRuleMapper.selectById(id);
        if (rule == null) {
            throw new ResourceNotFoundException("定价规则");
        }
        return rule;
    }

    /**
     * 校验并规范化出发/到达机场码：可空（通配）、三字码、from≠to、
     * 提供的码须存在于 airports 表。
     *
     * @return [fromUpperOrNull, toUpperOrNull]
     */
    private String[] validateAndNormalize(String fromCode, String toCode) {
        String upperFrom = normalizeCode(fromCode);
        String upperTo = normalizeCode(toCode);
        if (upperFrom != null && upperFrom.equals(upperTo)) {
            throw new BadRequestException("出发与到达机场不能相同");
        }
        for (String code : new String[]{upperFrom, upperTo}) {
            if (code == null) {
                continue;
            }
            Long exists = airportMapper.selectCount(
                    new LambdaQueryWrapper<Airport>().eq(Airport::getCode, code));
            if (exists == 0) {
                throw new BadRequestException("机场代码 " + code + " 不存在，请先在机场管理中创建");
            }
        }
        return new String[]{upperFrom, upperTo};
    }

    private String normalizeCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return code.trim().toUpperCase(Locale.ROOT);
    }

    /** 日期窗口校验：start ≤ end（都提供时）。@return [start, end] */
    private LocalDate[] validateWindow(LocalDate startDate, LocalDate endDate) {
        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            throw new BadRequestException("生效起始日期不能晚于结束日期");
        }
        return new LocalDate[]{startDate, endDate};
    }

    /** adjustPercent ±50 兜底（注解之外的第二道防线）并规整 2 位小数。 */
    private BigDecimal normalizeAdjust(BigDecimal adjust) {
        if (adjust == null) {
            throw new BadRequestException("调整幅度不能为空");
        }
        BigDecimal scaled = adjust.setScale(2, java.math.RoundingMode.HALF_UP);
        if (scaled.abs().compareTo(ADJUST_LIMIT) > 0) {
            throw new BadRequestException("调整幅度须在 [-50.00, 50.00] 之间");
        }
        return scaled;
    }
}