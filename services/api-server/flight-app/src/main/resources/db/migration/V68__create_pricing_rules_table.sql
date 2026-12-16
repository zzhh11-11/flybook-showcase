/*
 * V68__create_pricing_rules_table.sql
 *
 * 动机：PricingService.calculatePrice 的全部系数（季节/时段/星期/航司/机型/
 * 提前订票/余票/竞争）硬编码，且没有航线维度定价能力——无法表达
 * "热门航线上浮 15%、支线淡季打折"这类运营策略。
 *
 * 本迁移建立 pricing_rules 表：按航线（或全局）对"新生成航班"的基准价
 * 施加百分比上浮/下调。语义与 routes 表（V67）对齐：
 *   - 只影响新生成航班（价格生成时固化），已有航班、已售订单、搜索展示
 *     不受冲击；无规则命中 = 不加价；规则不可用 = fail-open 不加价。
 *   - 多规则命中时按 priority 升序依次相乘 (1 + adjust_percent/100)。
 *
 * 匹配语义：from_code/to_code 均为可空通配 —— 均 NULL=全局兜底规则，
 * 单边 NULL=该端任意（如 from_code='PEK' 匹配所有 PEK 出发航班）。
 * 不加 (from,to,日期) 唯一键：同航线多规则叠加是特性不是冲突。
 * 不插种子数据：规则完全由管理端创建（表可空启动，与 V67 DDL/数据
 * 解耦思路一致）。
 *
 * cabin_class 为 M2 预留字段（ALL/ECONOMY/BUSINESS/FIRST），V1 恒为
 * 'ALL'——规则作用于基准价层，全部舱位同比缩放（系统仅 3 舱位，
 * fare-class 级差异化属 M2 演进，业界 fare class 参考 ATPCO/RBD）。
 * 不外键 airports：消费方以三字码为语言，35 机场量级 join 开销可忽略。
 */

CREATE TABLE IF NOT EXISTS pricing_rules (
    id             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    name           VARCHAR(64)  NOT NULL COMMENT '规则名称',
    from_code      VARCHAR(8)   NULL COMMENT '出发机场 IATA 三字码；NULL=通配（与 to_code 均 NULL 时为全局规则）',
    to_code        VARCHAR(8)   NULL COMMENT '到达机场 IATA 三字码；NULL=通配',
    cabin_class    VARCHAR(16)  NOT NULL DEFAULT 'ALL' COMMENT '预留 M2：ALL/ECONOMY/BUSINESS/FIRST；V1 恒为 ALL（作用于基准价层，全部舱位同比）',
    adjust_percent DECIMAL(5,2) NOT NULL COMMENT '价格调整百分比：15.00=上浮15%，-10.00=下调10%；范围 [-50.00, 50.00]',
    start_date     DATE         NULL COMMENT '生效起始日期（含）；NULL=不限制',
    end_date       DATE         NULL COMMENT '生效结束日期（含）；NULL=不限制',
    priority       INT          NOT NULL DEFAULT 0 COMMENT '多规则叠加顺序，升序依次相乘',
    enabled        TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '1=启用；0=停用（仅影响新生成航班定价）',
    remark         VARCHAR(255) NULL COMMENT '备注',
    created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_pricing_rules_enabled (enabled, priority),
    KEY idx_pricing_rules_route (from_code, to_code)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = '航线动态定价规则表（仅影响新生成航班）';
