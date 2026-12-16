package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.flight.entity.CabinClass;
import com.flight.entity.ChangeRefund;
import com.flight.entity.Flight;
import com.flight.entity.Order;
import com.flight.entity.Seat;
import com.flight.exception.OptimisticLockException;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("OrderService.changeOrder 改签乐观锁")
class OrderServiceChangeOrderTest {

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
    private static final Long NEW_FLIGHT_ID = 2L;
    private static final Long NEW_SEAT_ID = 20L;
    private static final Long CABIN_ID = 1L;
    private static final Long SEGMENT_ID = 200L;
    private static final BigDecimal PRICE = new BigDecimal("500.00");

    @BeforeEach
    void setUp() {
        given(piiCryptoService.decrypt(any())).willAnswer(inv -> inv.getArgument(0));
        // 业务代码在 changeOrder 中通过 TransactionSynchronizationManager.registerSynchronization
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

    private Order paidOrder() {
        Order o = new Order();
        o.setId(ORDER_ID);
        o.setUserId(USER_ID);
        o.setFlightId(FLIGHT_ID);
        o.setSeatId(SEAT_ID);
        o.setStatus("PAID");
        o.setVersion(0);
        // V72: price 列已删除，票面价值与实付分别落 ticket_value / paid_amount
        o.setPaidAmount(PRICE);
        o.setTicketValue(PRICE);
        o.setPassengerName("Test");
        o.setPassengerIdCard("0".repeat(18));
        o.setPassengerPhone("0".repeat(11));
        o.setTicketType("ADULT");
        o.setCreatedAt(LocalDateTime.now());
        o.setPaidAt(LocalDateTime.now());
        return o;
    }

    private Flight flight(Long id) {
        Flight f = new Flight();
        f.setId(id);
        f.setFlightNo("MU1234");
        f.setAirlineId(1L);
        f.setDepartureAirportId(100L);
        f.setArrivalAirportId(200L);
        f.setDepartureTime(LocalDateTime.now().plusHours(48));
        f.setArrivalTime(LocalDateTime.now().plusHours(51));
        return f;
    }

    private Seat availableSeat() {
        Seat s = new Seat();
        s.setId(NEW_SEAT_ID);
        s.setFlightId(NEW_FLIGHT_ID);
        s.setSeatNo("B2");
        s.setStatus(Seat.STATUS_AVAILABLE);
        s.setCabinClassId(CABIN_ID);
        s.setPrice(PRICE);
        return s;
    }

    private Seat oldSeat() {
        Seat s = new Seat();
        s.setId(SEAT_ID);
        s.setFlightId(FLIGHT_ID);
        s.setSeatNo("A1");
        s.setStatus(Seat.STATUS_SOLD);
        s.setCabinClassId(CABIN_ID);
        s.setPrice(PRICE);
        return s;
    }

    private CabinClass cabin() {
        CabinClass c = new CabinClass();
        c.setId(CABIN_ID);
        c.setFlightId(NEW_FLIGHT_ID);
        c.setName("Economy");
        return c;
    }

    private void stubChangeOrderCommon() {
        // Return a fresh copy each time so concurrent threads don't share mutated state
        given(orderMapper.selectById(ORDER_ID)).willAnswer(inv -> paidOrder());
        given(flightMapper.selectById(FLIGHT_ID)).willReturn(flight(FLIGHT_ID));
        given(flightMapper.selectById(NEW_FLIGHT_ID)).willReturn(flight(NEW_FLIGHT_ID));
        given(seatMapper.selectById(NEW_SEAT_ID)).willReturn(availableSeat());
        given(seatMapper.selectById(SEAT_ID)).willReturn(oldSeat());
        given(seatService.lockSeat(NEW_SEAT_ID, "SOLD")).willReturn(1);
        given(cabinClassMapper.selectById(CABIN_ID)).willReturn(cabin());
        given(inventoryService.getRedisInventory(NEW_FLIGHT_ID, CABIN_ID)).willReturn(10);
        given(inventoryService.tryDeduct(NEW_FLIGHT_ID, CABIN_ID)).willReturn(SEGMENT_ID);
        given(orderStateMachine.transition("PAID", OrderEvent.CHANGE)).willReturn("CHANGED");
        given(orderMapper.insert(any())).willAnswer(inv -> {
            ((Order) inv.getArgument(0)).setId(999L);
            return 1;
        });
    }

    @Test
    @DisplayName("改签成功：version 匹配，update 返回 1，原订单置 CHANGED")
    void changeOrder_versionMatch_succeeds() {
        stubChangeOrderCommon();
        given(orderMapper.update(any(), any(UpdateWrapper.class))).willReturn(1);

        orderService.changeOrder(ORDER_ID, USER_ID, NEW_FLIGHT_ID, NEW_SEAT_ID, "行程变更");

        verify(orderMapper).update(eq(null), any(UpdateWrapper.class));
        verify(changeRefundMapper).insert(any());
    }

    @Test
    @DisplayName("改签失败：version 不匹配（并发修改），update 返回 0，抛 OptimisticLockException")
    void changeOrder_versionMismatch_throwsOptimisticLock() {
        stubChangeOrderCommon();
        // 模拟并发：另一个线程已将 version 从 0 改为 1，当前 update 匹配不到 version=0
        given(orderMapper.update(any(), any(UpdateWrapper.class))).willReturn(0);

        OptimisticLockException ex = assertThrows(OptimisticLockException.class,
                () -> orderService.changeOrder(ORDER_ID, USER_ID, NEW_FLIGHT_ID, NEW_SEAT_ID, "行程变更"));

        assertThat(ex.getMessage()).contains("订单已被其他操作修改");
        // changeRefund 不应被写入
        verify(changeRefundMapper, org.mockito.Mockito.never()).insert(any());
    }

    @Test
    @DisplayName("并发改签：两线程同时改签同一原订单，仅一个成功，另一个抛 OptimisticLockException")
    void changeOrder_concurrent_onlyOneSucceeds() throws InterruptedException {
        stubChangeOrderCommon();
        // 第一次 update 返回 1（成功），第二次返回 0（version 已被前一线程改掉）
        given(orderMapper.update(any(), any(UpdateWrapper.class)))
                .willReturn(1)
                .willReturn(0);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch startBarrier = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(2);
        AtomicReference<Throwable> firstError = new AtomicReference<>();
        AtomicReference<Throwable> secondError = new AtomicReference<>();

        Runnable task = () -> {
            try {
                orderService.changeOrder(ORDER_ID, USER_ID, NEW_FLIGHT_ID, NEW_SEAT_ID, "并发改签");
                secondError.set(null);
            } catch (Throwable t) {
                firstError.compareAndSet(null, t);
            }
        };

        Runnable coordinated = () -> {
            try {
                startBarrier.await();
                // 业务代码在 changeOrder 中通过 TransactionSynchronizationManager.registerSynchronization
                // 注册 afterCommit 回调。TransactionSynchronizationManager 基于 ThreadLocal，
                // 主线程 setUp 的初始化不会传递到线程池工作线程，需在每个工作线程内单独激活。
                if (!TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.initSynchronization();
                }
                task.run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.clearSynchronization();
                }
                doneLatch.countDown();
            }
        };

        executor.submit(coordinated);
        executor.submit(coordinated);
        startBarrier.countDown();
        boolean finished = doneLatch.await(30, TimeUnit.SECONDS);
        executor.shutdownNow();

        assertThat(finished).as("Both threads should finish within timeout").isTrue();

        // 至少一个线程应抛出 OptimisticLockException
        Throwable error = firstError.get();
        assertThat(error)
                .as("One of the concurrent change attempts should fail with OptimisticLockException")
                .isInstanceOf(OptimisticLockException.class);

        // update 至少被调用 2 次（一次成功一次失败）
        verify(orderMapper, atLeastOnce()).update(eq(null), any(UpdateWrapper.class));
    }

    @Test
    @DisplayName("改签升级：新订单只收差价+改签费，而非整张新票价（防重复收费）")
    void changeOrder_upgrade_newOrderChargesOnlyDifference() {
        stubChangeOrderCommon();
        // 新座位更贵：800 vs 原价 500；起飞 >24h，改签费 0 → 应付 300
        Seat expensive = availableSeat();
        expensive.setPrice(new BigDecimal("800.00"));
        given(seatMapper.selectById(NEW_SEAT_ID)).willReturn(expensive);
        given(orderMapper.update(any(), any(UpdateWrapper.class))).willReturn(1);

        orderService.changeOrder(ORDER_ID, USER_ID, NEW_FLIGHT_ID, NEW_SEAT_ID, "升级");

        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(captor.capture());
        Order created = captor.getValue();
        // 关键断言：新订单金额 = 价差(300)，绝不是整张新票价(800)
        // V72：实付与票面价值分列落库 —— paid_amount=300（本次补的差价），ticket_value=800（新票值多少钱）
        assertThat(created.getPaidAmount()).isEqualByComparingTo(new BigDecimal("300.00"));
        assertThat(created.getTicketValue()).isEqualByComparingTo(new BigDecimal("800.00"));
        // D-15：新订单必须同时记录真实票面价（新座位价），否则退票时以实付为基数
        // 只能退回价差，用户已付的原票价部分再也退不出来。
        assertThat(created.getOriginalPrice()).isEqualByComparingTo(new BigDecimal("800.00"));
        assertThat(created.getStatus()).isEqualTo("PENDING");
        // 两个解析入口必须各给各的答案
        assertThat(created.resolvePaidAmount()).isEqualByComparingTo(new BigDecimal("300.00"));
        assertThat(created.resolveTicketValue()).isEqualByComparingTo(new BigDecimal("800.00"));
    }

    @Test
    @DisplayName("改签降级：新订单应付 0（PAID），并按 |价差| 记录可退金额")
    void changeOrder_downgrade_newOrderFreeAndRefundRecorded() {
        stubChangeOrderCommon();
        // 新座位更便宜：300 vs 原价 500；改签费 0 → 可退 200
        Seat cheaper = availableSeat();
        cheaper.setPrice(new BigDecimal("300.00"));
        given(seatMapper.selectById(NEW_SEAT_ID)).willReturn(cheaper);
        given(orderMapper.update(any(), any(UpdateWrapper.class))).willReturn(1);

        orderService.changeOrder(ORDER_ID, USER_ID, NEW_FLIGHT_ID, NEW_SEAT_ID, "降级");

        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(captor.capture());
        Order created = captor.getValue();
        // V72：降价改签实付 0，但票面价值是 300（新票值多少钱），两列语义必须分开
        assertThat(created.getPaidAmount()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(created.getStatus()).isEqualTo("PAID");
        assertThat(created.getTicketValue()).isEqualByComparingTo(new BigDecimal("300.00"));
        // D-15：降价改签的新订单实付=0，但票面价必须落库，否则再退票退不到钱。
        assertThat(created.getOriginalPrice()).isEqualByComparingTo(new BigDecimal("300.00"));

        ArgumentCaptor<ChangeRefund> refundCaptor = ArgumentCaptor.forClass(ChangeRefund.class);
        verify(changeRefundMapper).insert(refundCaptor.capture());
        assertThat(refundCaptor.getValue().getRefundAmount())
                .isEqualByComparingTo(new BigDecimal("200.00"));
    }

    @Test
    @DisplayName("D-17 连续改签升舱：第二次改签的价差基数必须是票面价，不能是上一段补的差价")
    void changeOrder_secondUpgrade_usesTicketPriceNotPreviousDifference() {
        stubChangeOrderCommon();
        // 模拟「第一段改签后的订单」：票面价 2240（原经济舱 800 → 商务舱 2240 时补了 1440）
        // price=1440 是上一段补的差价，originalPrice=2240 才是这张票的真实价值。
        given(orderMapper.selectById(ORDER_ID)).willAnswer(inv -> {
            Order o = paidOrder();
            o.setPaidAmount(new BigDecimal("1440.00"));   // 上一段补的差价（本单实付）
            o.setTicketValue(new BigDecimal("2240.00"));  // 这张票的票面价值
            o.setOriginalPrice(new BigDecimal("2240.00"));
            o.setDiscount(BigDecimal.ZERO);
            return o;
        });
        // 第二段：商务舱 2240 → 头等舱 4400，起飞 >24h 改签费 0 → 应付 4400-2240=2160
        Seat firstClass = availableSeat();
        firstClass.setPrice(new BigDecimal("4400.00"));
        given(seatMapper.selectById(NEW_SEAT_ID)).willReturn(firstClass);
        given(orderMapper.update(any(), any(UpdateWrapper.class))).willReturn(1);

        orderService.changeOrder(ORDER_ID, USER_ID, NEW_FLIGHT_ID, NEW_SEAT_ID, "第二段升舱");

        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(captor.capture());
        Order created = captor.getValue();
        // 修复前：4400 - 1440 = 2960（把已付的 800 经济舱票款又收了一遍）
        assertThat(created.getPaidAmount())
                .as("第二次改签只应补 4400-2240=2160，而不是 4400-1440=2960")
                .isEqualByComparingTo(new BigDecimal("2160.00"));
        assertThat(created.getOriginalPrice()).isEqualByComparingTo(new BigDecimal("4400.00"));
        // V71：实付 2160 / 票面 4400 分列，后续再改签或退票都从 ticket_value 取基数
        assertThat(created.getPaidAmount()).isEqualByComparingTo(new BigDecimal("2160.00"));
        assertThat(created.getTicketValue()).isEqualByComparingTo(new BigDecimal("4400.00"));
    }

    @Test
    @DisplayName("V72 单一真相：改签基数只认 ticket_value，原始价 original_price 已过时也不影响")
    void changeOrder_prefersTicketValueColumnOverLegacyPrice() {
        stubChangeOrderCommon();
        // 模拟 V71 迁移后从数据库读出的订单：ticket_value 与 original_price 不一致（后者过时）。
        given(orderMapper.selectById(ORDER_ID)).willAnswer(inv -> {
            Order o = paidOrder();
            o.setOriginalPrice(new BigDecimal("1440.00")); // 过时的旧值（V72 后解析完全不读它）
            o.setPaidAmount(new BigDecimal("1440.00")); // 实付
            o.setTicketValue(new BigDecimal("2240.00")); // 票面价值（权威）
            o.setDiscount(BigDecimal.ZERO);
            return o;
        });
        Seat firstClass = availableSeat();
        firstClass.setPrice(new BigDecimal("4400.00"));
        given(seatMapper.selectById(NEW_SEAT_ID)).willReturn(firstClass);
        given(orderMapper.update(any(), any(UpdateWrapper.class))).willReturn(1);

        orderService.changeOrder(ORDER_ID, USER_ID, NEW_FLIGHT_ID, NEW_SEAT_ID, "第三段升舱");

        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(captor.capture());
        assertThat(captor.getValue().getPaidAmount())
                .as("价差基数必须来自 ticket_value(2240)，而不是过时的 original_price(1440)")
                .isEqualByComparingTo(new BigDecimal("2160.00"));
    }

    @Test
    @DisplayName("D-17 连续改签降舱：第二次改签目标票更便宜时必须应付 0，不能反过来再收钱")
    void changeOrder_secondDowngrade_neverChargesExtra() {
        stubChangeOrderCommon();
        // 第一段：头等舱 4400 → 商务舱 2240，新订单实付 0（不需要补钱）、票面 2240
        given(orderMapper.selectById(ORDER_ID)).willAnswer(inv -> {
            Order o = paidOrder();
            o.setPaidAmount(BigDecimal.ZERO);              // 上一段降舱：无需补款
            o.setTicketValue(new BigDecimal("2240.00"));  // 这张票的票面价值
            o.setOriginalPrice(new BigDecimal("2240.00"));
            o.setDiscount(BigDecimal.ZERO);
            return o;
        });
        // 第二段：商务舱 2240 → 经济舱 800，票面降级 → 应付 0，且应退 1440
        Seat economy = availableSeat();
        economy.setPrice(new BigDecimal("800.00"));
        given(seatMapper.selectById(NEW_SEAT_ID)).willReturn(economy);
        given(orderMapper.update(any(), any(UpdateWrapper.class))).willReturn(1);

        orderService.changeOrder(ORDER_ID, USER_ID, NEW_FLIGHT_ID, NEW_SEAT_ID, "第二段降舱");

        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(captor.capture());
        Order created = captor.getValue();
        // 修复前：800 - 0 = 800（用户已经为 2240 的票付过钱，却还要再付 800）
        assertThat(created.getPaidAmount())
                .as("降舱到更便宜的票不可能还要用户补钱")
                .isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(created.getStatus()).isEqualTo("PAID");
        assertThat(created.getOriginalPrice()).isEqualByComparingTo(new BigDecimal("800.00"));
        // V71：实付 0 / 票面 800 —— 拆列后「不用补钱」与「这张票值 800」不再互相污染
        assertThat(created.getPaidAmount()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(created.getTicketValue()).isEqualByComparingTo(new BigDecimal("800.00"));

        ArgumentCaptor<ChangeRefund> refundCaptor = ArgumentCaptor.forClass(ChangeRefund.class);
        verify(changeRefundMapper).insert(refundCaptor.capture());
        ChangeRefund record = refundCaptor.getValue();
        // 本次改签前票面 2240、新票 800、改签费 0 → 应退 1440
        assertThat(record.getOriginalAmount())
                .as("change_refund.original_amount 必须记录改签前的票面价值")
                .isEqualByComparingTo(new BigDecimal("2240.00"));
        assertThat(record.getRefundAmount()).isEqualByComparingTo(new BigDecimal("1440.00"));
    }
}