package com.flight.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.flight.dto.response.OrderStatsVO;
import com.flight.entity.Order;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.OrderMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * {@link OrderStatsService} 金额口径测试。
 *
 * <p>背景：V71 把 orders.price 拆成 paid_amount（本单实付）+ ticket_value（票面价值），
 * V72 删除 price 列并移除所有回退分支。用户「累计消费 / 年度消费 / 月度消费」必须按
 * 实付统计，否则改签订单会被按票面价重复计数（改签链上每张票都记一次票面价）。
 * 本测试专门构造 paid_amount 与 ticket_value 严重不一致的订单，确保统计只认 paid_amount。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("OrderStatsService 金额口径（V72: 统计只认 paid_amount）")
class OrderStatsServiceAmountTest {

    @Mock
    private OrderMapper orderMapper;

    @Mock
    private FlightMapper flightMapper;

    @Mock
    private AirportMapper airportMapper;

    @InjectMocks
    private OrderStatsService orderStatsService;

    @BeforeAll
    static void initTableInfo() {
        if (TableInfoHelper.getTableInfo(Order.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        }
    }

    /** paid_amount 与 ticket_value 刻意不一致：前者是消费统计口径，后者绝不能被算进去。 */
    private Order paidOrder(Long id, String paidAmount, String ticketValue) {
        Order o = new Order();
        o.setId(id);
        o.setOrderNo("STATS" + id);
        o.setUserId(1L);
        o.setFlightId(10L);
        o.setStatus("PAID");
        o.setPaidAmount(new BigDecimal(paidAmount));
        o.setTicketValue(new BigDecimal(ticketValue));
        o.setCreatedAt(LocalDateTime.now());
        o.setPaidAt(LocalDateTime.now());
        return o;
    }

    @Test
    @DisplayName("累计消费按 paid_amount 统计，不受票面价值 ticket_value 干扰")
    void totalSpentUsesPaidAmount() {
        // 三笔实付 100 + 200 + 300 = 600，而票面价值全是 9999（改签链上的整票价格）
        given(orderMapper.selectList(any())).willReturn(List.of(
                paidOrder(1L, "100.00", "9999.00"),
                paidOrder(2L, "200.00", "9999.00"),
                paidOrder(3L, "300.00", "9999.00")));
        given(flightMapper.selectBatchIds(any())).willReturn(List.of());

        OrderStatsVO vo = orderStatsService.getStats(1L);

        assertThat(vo.getTotalSpent())
                .as("累计消费必须等于 paid_amount 之和 600.00，而不是 ticket_value 之和")
                .isEqualByComparingTo("600.00");
        assertThat(vo.getCurrentYearSpent())
                .as("年度消费同样按 paid_amount")
                .isEqualByComparingTo("600.00");
        assertThat(vo.getMonthlyStats()).isNotEmpty();
        BigDecimal monthly = vo.getMonthlyStats().stream()
                .map(OrderStatsVO.MonthlyStat::getSpent)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(monthly)
                .as("月度消费合计也必须等于 paid_amount 之和")
                .isEqualByComparingTo("600.00");
    }

    @Test
    @DisplayName("降价改签订单实付 0：计入订单数但不计入消费金额")
    void zeroPaidChangeOrderAddsNoSpending() {
        Order freeChange = paidOrder(4L, "0.00", "800.00"); // 降舱改签：实付 0、票面 800
        given(orderMapper.selectList(any())).willReturn(List.of(freeChange));
        given(flightMapper.selectBatchIds(any())).willReturn(List.of());

        OrderStatsVO vo = orderStatsService.getStats(1L);

        assertThat(vo.getPaidOrders()).isEqualTo(1);
        assertThat(vo.getTotalSpent())
                .as("实付 0 的改签订单不能按 ticket_value=800 计入消费")
                .isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("V72 无回退：paid_amount 为空时计 0，不再退回任何旧列")
    void missingPaidAmountAddsNoSpending() {
        Order broken = new Order();
        broken.setId(5L);
        broken.setOrderNo("STATS5");
        broken.setUserId(1L);
        broken.setFlightId(10L);
        broken.setStatus("PAID");
        broken.setPaidAmount(null); // 数据库列为 NOT NULL，只有手工构造的对象才会出现
        broken.setTicketValue(new BigDecimal("800.00"));
        broken.setCreatedAt(LocalDateTime.now());
        broken.setPaidAt(LocalDateTime.now());
        given(orderMapper.selectList(any())).willReturn(List.of(broken));
        given(flightMapper.selectBatchIds(any())).willReturn(List.of());

        OrderStatsVO vo = orderStatsService.getStats(1L);

        assertThat(vo.getPaidOrders()).isEqualTo(1);
        assertThat(vo.getTotalSpent())
                .as("V72 起 paid_amount 是唯一真相，缺失即 0，不得回退到票面价值")
                .isEqualByComparingTo("0.00");
    }
}
