package com.flight.dto.request;

import lombok.Builder;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 后台订单列表查询 / 导出的多条件过滤对象。
 *
 * <p>用于 {@code /api/admin/orders} 与 {@code /api/admin/orders/export}，以
 * {@code @ModelAttribute} 方式绑定查询串参数，避免控制器与服务层出现超长参数列表。
 * 所有字段均可空，缺省表示该维度不参与过滤。</p>
 */
@Data
@Builder
public class OrderSearchCondition {

    /** 订单号模糊匹配。 */
    private String orderNo;

    /** 多字段模糊匹配（订单号 / 用户邮箱 / 手机号 / 航班号）。 */
    private String keyword;

    /** 订单状态精确匹配。 */
    private String status;

    /** 创建时间下界（含）。 */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate startDate;

    /** 创建时间上界（含）。 */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate endDate;

    /** 订单金额下界。 */
    private BigDecimal minAmount;

    /** 订单金额上界。 */
    private BigDecimal maxAmount;

    /** 航空公司代码。 */
    private String airline;

    /** 航班号模糊匹配。 */
    private String flightNo;

    /** 出发城市精确匹配。 */
    private String depCity;

    /** 到达城市精确匹配。 */
    private String arrCity;

    /** 支付渠道。 */
    private String paymentChannel;

    /** 是否使用优惠券：true → 已使用，false → 未使用。 */
    private Boolean couponUsed;

    /** 联系人姓名 / 电话模糊匹配。 */
    private String contactKeyword;
}
