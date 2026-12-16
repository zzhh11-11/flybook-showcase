package com.flight.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flight.entity.PricingRule;
import org.apache.ibatis.annotations.Mapper;

/**
 * 定价规则 Mapper。列表筛选用 LambdaQueryWrapper（见 PricingRuleService），
 * 无自定义 SQL。
 */
@Mapper
public interface PricingRuleMapper extends BaseMapper<PricingRule> {
}
