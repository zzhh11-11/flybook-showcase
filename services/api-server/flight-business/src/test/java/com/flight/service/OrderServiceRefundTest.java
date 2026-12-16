package com.flight.service;

import com.flight.dto.response.OrderVO;
import com.flight.dto.response.PaymentVO;
import com.flight.entity.ChangeRefund;
import com.flight.entity.Flight;
import com.flight.entity.Order;
import com.flight.entity.Seat;
import com.flight.entity.User;
import com.flight.event.RefundCompletedEvent;
import com.flight.mapper.AirlineMapper;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.AuditLogMapper;
import com.flight.mapper.CabinClassMapper;
import com.flight.mapper.ChangeRefundMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.MilesCompensationRecordMapper;
import com.flight.mapper.OrderMapper;
import com.flight.mapper.PassengerMapper;
import com.flight.mapper.PaymentRecordMapper;
import com.flight.mapper.SeatMapper;
import com.flight.mapper.UserMapper;
import com.flight.mapper.WaitingQueueMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Regression tests for NEW-BUG-2: 退款管理员审核永远不生效.
 *
 * <p>Root cause: {@code checkRefundIdempotency} short-circuited on ANY
 * non-CHANNEL_FAILED change_refund record, including the PENDING record
 * inserted by the user's refund request. As a result the admin audit logic
 * (channel refund, status transition, mileage deduction) never executed.
 *
 * <p>Fix: the admin-audit call site now only short-circuits on terminal /
 * already-audited records (APPROVED / REJECTED / REFUNDED / REFUND_REJECTED);
 * a PENDING record no longer blocks the audit.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("NEW-BUG-2 退款管理员审核幂等修复")
class OrderServiceRefundTest {

    @Mock private OrderMapper orderMapper;
    @Mock private OrderStateMachine orderStateMachine;
    @Mock private FlightMapper flightMapper;
    @Mock private SeatMapper seatMapper;
    @Mock private AirlineMapper airlineMapper;
    @Mock private AirportMapper airportMapper;
    @Mock private CabinClassMapper cabinClassMapper;
    @Mock private SeatService seatService;
    @Mock private ChangeRefundMapper changeRefundMapper;
    @Mock private PaymentRecordMapper paymentRecordMapper;
    @Mock private UserMapper userMapper;
    @Mock private WaitingService waitingService;
    @Mock private MemberService memberService;
    @Mock private InventoryService inventoryService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private RedisLockService redisLockService;
    @Mock private PiiCryptoService piiCryptoService;
    @Mock private MilesCompensationRecordMapper milesCompensationRecordMapper;
    @Mock private AuditLogMapper auditLogMapper;
    @Mock private PaymentService paymentService;
    @Mock private PassengerMapper passengerMapper;
    @Mock private CouponService couponService;
    @Mock private CacheService cacheService;
    @Mock private OutboxPublisher outboxPublisher;
    @Mock private WaitingQueueMapper waitingQueueMapper;

    @InjectMocks
    private OrderService orderService;

    private static final Long USER_ID = 100L;
    private static final Long ORDER_ID = 50L;
    private static final Long FLIGHT_ID = 1L;
    private static final Long SEAT_ID = 10L;
    private static final Long SEGMENT_ID = 200L;
    private static final BigDecimal TICKET_PRICE = new BigDecimal("500.00");

    @BeforeEach
    void setUp() {
        given(piiCryptoService.decrypt(any())).willAnswer(inv -> inv.getArgument(0));
        given(redisLockService.tryLock(eq("refund:" + ORDER_ID), eq(USER_ID.toString()), anyLong()))
                .willReturn(true);
        // @InjectMocks uses constructor injection for @RequiredArgsConstructor final fields,
        // but does NOT inject @Autowired @Lazy non-final fields. Inject manually.
        ReflectionTestUtils.setField(orderService, "paymentService", paymentService);
        // 业务代码在 auditRefund 中通过 TransactionSynchronizationManager.registerSynchronization
        // 注册 afterCommit 回调，纯 Mockito 测试无事务上下文，需要手动激活。
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.initSynchronization();
        }
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private Order refundPendingOrder() {
        Order o = new Order();
        o.setId(ORDER_ID);
        o.setUserId(USER_ID);
        o.setFlightId(FLIGHT_ID);
        o.setSeatId(SEAT_ID);
        o.setSegmentId(SEGMENT_ID);
        o.setStatus("REFUND_PENDING");
        o.setVersion(0);
        // V72: price 列已删除，实付与票面价值分列落库
        o.setPaidAmount(TICKET_PRICE);
        o.setTicketValue(TICKET_PRICE);
        o.setCreatedAt(LocalDateTime.now());
        return o;
    }

    private Flight flight() {
        Flight f = new Flight();
        f.setId(FLIGHT_ID);
        f.setFlightNo("MU1234");
        f.setAirlineId(1L);
        f.setDepartureAirportId(100L);
        f.setArrivalAirportId(200L);
        f.setDepartureTime(LocalDateTime.now().plusHours(48));
        f.setArrivalTime(LocalDateTime.now().plusHours(51));
        return f;
    }

    private Seat seat() {
        Seat s = new Seat();
        s.setId(SEAT_ID);
        s.setFlightId(FLIGHT_ID);
        s.setSeatNo("A1");
        s.setStatus(Seat.STATUS_SOLD);
        s.setCabinClassId(1L);
        s.setPrice(TICKET_PRICE);
        return s;
    }

    private User platinumUser() {
        User u = new User();
        u.setId(USER_ID);
        u.setMemberLevel("PLATINUM");
        return u;
    }

    private PaymentVO successPaymentVO() {
        PaymentVO vo = new PaymentVO();
        vo.setSuccess(true);
        vo.setStatus("SUCCESS");
        vo.setMessage("退款成功");
        return vo;
    }

    /** change_refund record in PENDING state — created by the user's refund request. */
    private ChangeRefund pendingChangeRefund() {
        ChangeRefund cr = new ChangeRefund();
        cr.setId(1L);
        cr.setOrderId(ORDER_ID);
        cr.setType("REFUND");
        cr.setOriginalAmount(TICKET_PRICE);
        cr.setFee(BigDecimal.ZERO);
        cr.setRefundAmount(TICKET_PRICE);
        cr.setReason("行程变更");
        cr.setStatus("PENDING");
        cr.setCreatedAt(LocalDateTime.now());
        return cr;
    }

    /** change_refund record in APPROVED state — a previous audit already processed the refund. */
    private ChangeRefund approvedChangeRefund() {
        ChangeRefund cr = new ChangeRefund();
        cr.setId(2L);
        cr.setOrderId(ORDER_ID);
        cr.setType("REFUND");
        cr.setOriginalAmount(TICKET_PRICE);
        cr.setFee(BigDecimal.ZERO);
        cr.setRefundAmount(TICKET_PRICE);
        cr.setReason("审核通过");
        cr.setStatus("APPROVED");
        cr.setCreatedAt(LocalDateTime.now());
        return cr;
    }

    // ------------------------------------------------------------------
    // Scenario 1: PENDING record exists → admin audit must NOT be
    // short-circuited. The full audit pipeline (channel refund, status
    // transition, mileage deduction) must execute. This is the core
    // regression test for NEW-BUG-2.
    // ------------------------------------------------------------------

    @Test
    @DisplayName("管理员审核时存在 PENDING 记录应正常执行审核")
    void adminApproveRefund_withPendingRecord_executesSuccessfully() {
        Order order = refundPendingOrder();
        given(orderMapper.selectById(ORDER_ID)).willReturn(order);
        given(flightMapper.selectById(FLIGHT_ID)).willReturn(flight());
        given(seatMapper.selectById(SEAT_ID)).willReturn(seat());
        given(memberService.getMemberInfo(USER_ID)).willReturn(platinumUser());
        given(paymentService.processRefund(eq(ORDER_ID), eq(USER_ID), any())).willReturn(successPaymentVO());
        given(orderStateMachine.transition("REFUND_PENDING", OrderEvent.REFUND)).willReturn("REFUNDED");
        given(orderMapper.update(any(), any())).willReturn(1);
        // The latest change_refund record is PENDING (created by the user's
        // refund request). This must NOT short-circuit the admin audit, AND
        // must be returned by findPendingRefundRecord so the audit UPDATEs
        // it to APPROVED (NEW-BUG-4 fix: never INSERT a second REFUND row,
        // which would violate uk_change_refund_order_type).
        given(changeRefundMapper.selectOne(any())).willReturn(pendingChangeRefund());

        OrderVO result = orderService.auditRefund(ORDER_ID, true, "审核通过");

        assertThat(result).isNotNull();
        // Order status transitioned to REFUNDED
        assertThat(result.getStatus()).isEqualTo("REFUNDED");

        // The existing PENDING change_refund record was UPDATEd to APPROVED
        // (audit proceeded — but no INSERT, because of uk_change_refund_order_type)
        ArgumentCaptor<ChangeRefund> crCaptor = ArgumentCaptor.forClass(ChangeRefund.class);
        verify(changeRefundMapper).updateById(crCaptor.capture());
        assertThat(crCaptor.getValue().getStatus()).isEqualTo("APPROVED");
        // The UPDATEd record keeps the same id (1L) from the PENDING row
        assertThat(crCaptor.getValue().getId()).isEqualTo(1L);
        // No new INSERT performed (would violate the unique constraint)
        verify(changeRefundMapper, never()).insert(any());

        // Payment channel refund was called — proves the audit was NOT short-circuited
        verify(paymentService).processRefund(eq(ORDER_ID), eq(USER_ID), any());

        // Seat released
        verify(seatService).releaseSeat(SEAT_ID);

        // Inventory restored
        verify(inventoryService).restore(SEGMENT_ID);

        // Miles deducted
        verify(memberService).deductMiles(eq(USER_ID), eq(TICKET_PRICE), any());

        // RefundCompletedEvent published
        verify(eventPublisher).publishEvent(any(RefundCompletedEvent.class));
    }

    // ------------------------------------------------------------------
    // Scenario 2: APPROVED record exists → admin audit IS short-circuited
    // (idempotency: a duplicate audit must not re-run the channel refund).
    // ------------------------------------------------------------------

    @Test
    @DisplayName("重复审核 APPROVED 记录应被短路")
    void adminApproveRefund_withApprovedRecord_shortCircuits() {
        Order order = refundPendingOrder();
        given(orderMapper.selectById(ORDER_ID)).willReturn(order);
        // The latest change_refund record is APPROVED — a previous audit
        // already processed this refund. The duplicate audit must short-circuit.
        given(changeRefundMapper.selectOne(any())).willReturn(approvedChangeRefund());

        OrderVO result = orderService.auditRefund(ORDER_ID, true, "再次审核");

        assertThat(result).isNotNull();
        // Returned the order as-is (still REFUND_PENDING from the order table;
        // the short-circuit returns toOrderVO(order) without any transition)
        assertThat(result.getStatus()).isEqualTo("REFUND_PENDING");

        // Payment channel NOT called — short-circuited
        verify(paymentService, never()).processRefund(anyLong(), anyLong(), any());

        // Order NOT updated — short-circuited
        verify(orderMapper, never()).update(any(), any());

        // No new change_refund record inserted — short-circuited
        verify(changeRefundMapper, never()).insert(any());

        // Seat NOT released
        verify(seatService, never()).releaseSeat(anyLong());

        // Miles NOT deducted
        verify(memberService, never()).deductMiles(anyLong(), any(BigDecimal.class), any());

        // No refund event published
        verify(eventPublisher, never()).publishEvent(any(RefundCompletedEvent.class));
    }

    // ------------------------------------------------------------------
    // Scenario 3 (D-15): 改签新订单退票必须按「新票票面价」而不是 price 计算。
    // 降价改签产生的新订单 price=0（只承载本次应付），若以 price 为退款基数，
    // 用户退票只能拿回 0 元，而原订单已是 CHANGED 无法再退——已付票款凭空蒸发。
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D-15 改签新订单退票：退款基数为票面价而非 price(0)")
    void refundOrder_changedOrder_usesTicketPriceAsBase() {
        BigDecimal ticketPrice = new BigDecimal("420.00");
        Order changedOrder = new Order();
        changedOrder.setId(ORDER_ID);
        changedOrder.setUserId(USER_ID);
        changedOrder.setFlightId(FLIGHT_ID);
        changedOrder.setSeatId(SEAT_ID);
        changedOrder.setStatus("PAID");
        changedOrder.setVersion(0);
        changedOrder.setPaidAmount(BigDecimal.ZERO);  // 降价改签：本次实付 0
        changedOrder.setTicketValue(ticketPrice);     // 真实票面价
        changedOrder.setOriginalPrice(ticketPrice);   // 同步保留旧列，验证 V72 后不影响结果
        changedOrder.setDiscount(BigDecimal.ZERO);
        changedOrder.setCreatedAt(LocalDateTime.now());

        given(orderMapper.selectById(ORDER_ID)).willReturn(changedOrder);
        given(flightMapper.selectById(FLIGHT_ID)).willReturn(flight());
        given(memberService.getMemberInfo(USER_ID)).willReturn(platinumUser()); // 免手续费，便于精确断言
        given(changeRefundMapper.selectOne(any())).willReturn(null);
        given(changeRefundMapper.selectList(any())).willReturn(java.util.List.of());
        given(orderStateMachine.transition("PAID", OrderEvent.REQUEST_REFUND)).willReturn("REFUND_PENDING");
        given(orderMapper.update(any(), any())).willReturn(1);

        orderService.refundOrder(ORDER_ID, USER_ID, "改签后退票");

        ArgumentCaptor<ChangeRefund> captor = ArgumentCaptor.forClass(ChangeRefund.class);
        verify(changeRefundMapper).insert(captor.capture());
        ChangeRefund created = captor.getValue();
        // 修复前：originalAmount=0、refundAmount=0（用户一分钱退不到）
        assertThat(created.getOriginalAmount()).isEqualByComparingTo(ticketPrice);
        assertThat(created.getRefundAmount()).isEqualByComparingTo(ticketPrice);
    }

    @Test
    @DisplayName("D-15 普通订单退票：退款基数仍是实付价（不被 originalPrice 干扰）")
    void refundOrder_normalOrder_stillUsesPaidPriceAsBase() {
        // 普通订单 originalPrice=票面价、discount>0、price=实付价。退款必须按实付价算，
        // 否则会按票面价多退钱。
        Order normalOrder = new Order();
        normalOrder.setId(ORDER_ID);
        normalOrder.setUserId(USER_ID);
        normalOrder.setFlightId(FLIGHT_ID);
        normalOrder.setSeatId(SEAT_ID);
        normalOrder.setStatus("PAID");
        normalOrder.setVersion(0);
        normalOrder.setPaidAmount(new BigDecimal("440.00"));   // 实付
        normalOrder.setTicketValue(new BigDecimal("500.00"));  // 票面价
        normalOrder.setDiscount(new BigDecimal("60.00"));      // 优惠
        normalOrder.setOriginalPrice(new BigDecimal("500.00"));
        normalOrder.setCreatedAt(LocalDateTime.now());

        given(orderMapper.selectById(ORDER_ID)).willReturn(normalOrder);
        given(flightMapper.selectById(FLIGHT_ID)).willReturn(flight());
        given(memberService.getMemberInfo(USER_ID)).willReturn(platinumUser());
        given(changeRefundMapper.selectOne(any())).willReturn(null);
        given(changeRefundMapper.selectList(any())).willReturn(java.util.List.of());
        given(orderStateMachine.transition("PAID", OrderEvent.REQUEST_REFUND)).willReturn("REFUND_PENDING");
        given(orderMapper.update(any(), any())).willReturn(1);

        orderService.refundOrder(ORDER_ID, USER_ID, "正常退票");

        ArgumentCaptor<ChangeRefund> captor = ArgumentCaptor.forClass(ChangeRefund.class);
        verify(changeRefundMapper).insert(captor.capture());
        assertThat(captor.getValue().getOriginalAmount()).isEqualByComparingTo(new BigDecimal("440.00"));
        assertThat(captor.getValue().getRefundAmount()).isEqualByComparingTo(new BigDecimal("440.00"));
    }

    // ------------------------------------------------------------------
    // Scenario 4 (V71): 金额拆分到 paid_amount / ticket_value 后，
    // 退款基数仍必须按原语义解析，不能因为换了列而改变退多少钱。
    // ------------------------------------------------------------------

    @Test
    @DisplayName("V71 改签新订单退票：paid_amount=0 但 ticket_value=420，退款基数取票面价")
    void refundOrder_changedOrderWithNewColumns_usesTicketValueColumn() {
        Order changedOrder = new Order();
        changedOrder.setId(ORDER_ID);
        changedOrder.setUserId(USER_ID);
        changedOrder.setFlightId(FLIGHT_ID);
        changedOrder.setSeatId(SEAT_ID);
        changedOrder.setStatus("PAID");
        changedOrder.setVersion(0);
        changedOrder.setPaidAmount(BigDecimal.ZERO);            // 降价改签：本次实付 0
        changedOrder.setTicketValue(new BigDecimal("420.00"));  // 权威票面价
        // 故意不写 originalPrice：模拟只写新列的订单（V71 之后的正常写入路径）。
        // 若解析逻辑没读 ticket_value，退款基数会退化到实付 0，用户一分钱退不到。
        changedOrder.setDiscount(BigDecimal.ZERO);
        changedOrder.setCreatedAt(LocalDateTime.now());

        given(orderMapper.selectById(ORDER_ID)).willReturn(changedOrder);
        given(flightMapper.selectById(FLIGHT_ID)).willReturn(flight());
        given(memberService.getMemberInfo(USER_ID)).willReturn(platinumUser());
        given(changeRefundMapper.selectOne(any())).willReturn(null);
        given(changeRefundMapper.selectList(any())).willReturn(java.util.List.of());
        given(orderStateMachine.transition("PAID", OrderEvent.REQUEST_REFUND)).willReturn("REFUND_PENDING");
        given(orderMapper.update(any(), any())).willReturn(1);

        orderService.refundOrder(ORDER_ID, USER_ID, "V71 改签后退票");

        ArgumentCaptor<ChangeRefund> captor = ArgumentCaptor.forClass(ChangeRefund.class);
        verify(changeRefundMapper).insert(captor.capture());
        assertThat(captor.getValue().getOriginalAmount()).isEqualByComparingTo(new BigDecimal("420.00"));
        assertThat(captor.getValue().getRefundAmount()).isEqualByComparingTo(new BigDecimal("420.00"));
    }

    @Test
    @DisplayName("V71 带优惠普通订单退票：paid_amount=440 / ticket_value=500，只能退实付 440")
    void refundOrder_discountedOrderWithNewColumns_refundsPaidAmount() {
        Order normalOrder = new Order();
        normalOrder.setId(ORDER_ID);
        normalOrder.setUserId(USER_ID);
        normalOrder.setFlightId(FLIGHT_ID);
        normalOrder.setSeatId(SEAT_ID);
        normalOrder.setStatus("PAID");
        normalOrder.setVersion(0);
        normalOrder.setPaidAmount(new BigDecimal("440.00"));    // 实付
        normalOrder.setTicketValue(new BigDecimal("500.00"));   // 票面
        normalOrder.setDiscount(new BigDecimal("60.00"));
        // 故意不写 originalPrice：只写新列，验证带优惠时仍按实付退
        normalOrder.setCreatedAt(LocalDateTime.now());

        given(orderMapper.selectById(ORDER_ID)).willReturn(normalOrder);
        given(flightMapper.selectById(FLIGHT_ID)).willReturn(flight());
        given(memberService.getMemberInfo(USER_ID)).willReturn(platinumUser());
        given(changeRefundMapper.selectOne(any())).willReturn(null);
        given(changeRefundMapper.selectList(any())).willReturn(java.util.List.of());
        given(orderStateMachine.transition("PAID", OrderEvent.REQUEST_REFUND)).willReturn("REFUND_PENDING");
        given(orderMapper.update(any(), any())).willReturn(1);

        orderService.refundOrder(ORDER_ID, USER_ID, "V71 优惠订单退票");

        ArgumentCaptor<ChangeRefund> captor = ArgumentCaptor.forClass(ChangeRefund.class);
        verify(changeRefundMapper).insert(captor.capture());
        // 拆列后最容易犯的错：看到 ticket_value=500 就按票面退 → 多退 60 元
        assertThat(captor.getValue().getOriginalAmount())
                .as("带优惠的普通订单退款基数必须是实付 440，不是票面 500")
                .isEqualByComparingTo(new BigDecimal("440.00"));
        assertThat(captor.getValue().getRefundAmount()).isEqualByComparingTo(new BigDecimal("440.00"));
    }
}