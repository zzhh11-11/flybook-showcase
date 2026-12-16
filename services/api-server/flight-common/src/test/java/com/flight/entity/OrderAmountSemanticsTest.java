package com.flight.entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V72 订单金额语义（paid_amount / ticket_value）回归测试。
 *
 * <p>背景：D-15（退款基数错）、D-16（退款超额）、D-17（连续改签重复收费）三个高危资金
 * 缺陷的共同根因是 {@code orders.price} 一列同时承载「本单实付」与「票面价值」。
 * V71 把它拆成 {@code paid_amount}（实付）与 {@code ticket_value}（票面价值），
 * V72 删除了混用的 {@code price} 列与所有回退分支，两列成为唯一真相。</p>
 *
 * <p>本测试锁定「单一真相」语义：① 解析只读新列，不存在任何旧列回退路径；
 * ② 带优惠的普通订单退款按实付、不带优惠的改签订单按票面价；
 * ③ 两列互不干扰。</p>
 */
@DisplayName("V72 订单金额语义：paid_amount / ticket_value 为唯一真相")
class OrderAmountSemanticsTest {

    private static final BigDecimal PAID = new BigDecimal("1480.00");
    private static final BigDecimal TICKET = new BigDecimal("2240.00");

    private Order order() {
        Order o = new Order();
        o.setId(1L);
        o.setStatus("PAID");
        return o;
    }

    @Nested
    @DisplayName("resolvePaidAmount：实付金额")
    class ResolvePaidAmount {

        @Test
        @DisplayName("paid_amount 就是实付金额")
        void resolvesPaidAmountColumn() {
            Order o = order();
            o.setPaidAmount(PAID);

            assertThat(o.resolvePaidAmount()).isEqualByComparingTo(PAID);
        }

        @Test
        @DisplayName("paid_amount 为空时返回 0，不抛 NPE（无旧列可回退）")
        void returnsZeroWhenNull() {
            assertThat(order().resolvePaidAmount()).isEqualByComparingTo(BigDecimal.ZERO);
        }

        @Test
        @DisplayName("paid_amount 为 0（降价改签无需补款）时返回 0，不能被当成空值")
        void zeroPaidAmountIsNotTreatedAsNull() {
            Order o = order();
            o.setPaidAmount(BigDecimal.ZERO);
            o.setTicketValue(new BigDecimal("800.00"));

            assertThat(o.resolvePaidAmount()).isEqualByComparingTo(BigDecimal.ZERO);
        }
    }

    @Nested
    @DisplayName("resolveTicketValue：票面价值")
    class ResolveTicketValue {

        @Test
        @DisplayName("ticket_value 就是票面价（改签链：实付 1480，票面 2240）")
        void resolvesTicketValueColumn() {
            Order o = order();
            o.setPaidAmount(PAID);
            o.setTicketValue(TICKET);

            assertThat(o.resolveTicketValue()).isEqualByComparingTo(TICKET);
        }

        @Test
        @DisplayName("连续改签：第三单实付 2264.80、票面 4180，解析结果必须是票面 4180")
        void chainedChangeResolvesToTicketValue() {
            Order o = order();
            o.setPaidAmount(new BigDecimal("2264.80"));
            o.setTicketValue(new BigDecimal("4180.00"));
            o.setDiscount(BigDecimal.ZERO);

            assertThat(o.resolveTicketValue()).isEqualByComparingTo("4180.00");
        }

        @Test
        @DisplayName("普通订单带优惠：退款基数按实付，不按打折前的票面价")
        void discountedNormalOrderResolvesToPaid() {
            Order o = order();
            o.setPaidAmount(new BigDecimal("440.00"));
            o.setTicketValue(new BigDecimal("500.00"));
            o.setDiscount(new BigDecimal("60.00"));

            assertThat(o.resolveTicketValue()).isEqualByComparingTo("440.00");
        }

        @Test
        @DisplayName("ticket_value 为空（仅测试构造对象会出现）时退化为实付，不抛 NPE")
        void fallsBackToPaidWhenTicketValueNull() {
            Order o = order();
            o.setPaidAmount(new BigDecimal("800.00"));

            assertThat(o.resolveTicketValue()).isEqualByComparingTo("800.00");
        }

        @Test
        @DisplayName("全空订单返回 0")
        void emptyOrderReturnsZero() {
            assertThat(order().resolveTicketValue()).isEqualByComparingTo(BigDecimal.ZERO);
        }
    }

    @Nested
    @DisplayName("两列互不干扰（拆分的核心价值）")
    class Independence {

        @Test
        @DisplayName("改签订单实付 0 / 票面 800：实付解析 0，票面解析 800")
        void downgradeOrderKeepsBothSemanticsSeparate() {
            Order o = order();
            o.setPaidAmount(BigDecimal.ZERO);
            o.setTicketValue(new BigDecimal("800.00"));
            o.setDiscount(BigDecimal.ZERO);

            assertThat(o.resolvePaidAmount()).isEqualByComparingTo(BigDecimal.ZERO);
            assertThat(o.resolveTicketValue()).isEqualByComparingTo("800.00");
        }

        @Test
        @DisplayName("普通订单无优惠：实付 == 票面")
        void normalOrderWithoutDiscountBothEqual() {
            Order o = order();
            o.setPaidAmount(new BigDecimal("800.00"));
            o.setTicketValue(new BigDecimal("800.00"));

            assertThat(o.resolvePaidAmount()).isEqualByComparingTo("800.00");
            assertThat(o.resolveTicketValue()).isEqualByComparingTo("800.00");
        }
    }
}
