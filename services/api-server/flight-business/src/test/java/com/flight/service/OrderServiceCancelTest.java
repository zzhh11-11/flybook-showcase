package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.flight.entity.Flight;
import com.flight.entity.Order;
import com.flight.entity.Seat;
import com.flight.exception.SeatConflictException;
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
import com.flight.service.PiiCryptoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("OrderService.cancelOrder 座位状态预校验")
class OrderServiceCancelTest {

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
    private static final Long SEAT_ID = 10L;
    private static final Long FLIGHT_ID = 1L;
    private static final Long SEGMENT_ID = 200L;

    @BeforeEach
    void setUp() {
        // toOrderVO 路径会调用 piiCryptoService，统一返回入参即可
        given(piiCryptoService.decrypt(any())).willAnswer(inv -> inv.getArgument(0));
        // 业务代码在 cancelOrder 中通过 TransactionSynchronizationManager.registerSynchronization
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

    private Order pendingOrder() {
        Order o = new Order();
        o.setId(ORDER_ID);
        o.setUserId(USER_ID);
        o.setFlightId(FLIGHT_ID);
        o.setSeatId(SEAT_ID);
        o.setSegmentId(SEGMENT_ID);
        o.setStatus("PENDING");
        o.setVersion(0);
        // V72: price 列已删除，实付与票面价值分列落库
        o.setPaidAmount(new BigDecimal("500.00"));
        o.setTicketValue(new BigDecimal("500.00"));
        o.setCreatedAt(LocalDateTime.now());
        return o;
    }

    private Seat seat(int status) {
        Seat s = new Seat();
        s.setId(SEAT_ID);
        s.setFlightId(FLIGHT_ID);
        s.setStatus(status);
        s.setPrice(new BigDecimal("500.00"));
        return s;
    }

    /** 触发已注册的 afterCommit 回调，模拟事务提交（notifyNext 现已推迟到提交后执行）。 */
    private void triggerAfterCommit() {
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);
    }

    @Test
    @DisplayName("正常取消：座位 SOLD 且无其他订单占用，取消成功")
    void cancelOrder_normal_succeeds() {
        Order order = pendingOrder();
        given(orderMapper.selectById(ORDER_ID)).willReturn(order);
        given(seatMapper.selectById(SEAT_ID)).willReturn(seat(Seat.STATUS_SOLD));
        // 无冲突订单
        given(orderMapper.selectOne(any(LambdaQueryWrapper.class))).willReturn(null);
        given(orderStateMachine.transition("PENDING", OrderEvent.CANCEL)).willReturn("CANCELLED");
        given(orderMapper.update(any(), any(UpdateWrapper.class))).willReturn(1);

        orderService.cancelOrder(ORDER_ID, USER_ID);
        // notifyNext 现在注册在 afterCommit，需模拟提交后才执行
        triggerAfterCommit();

        verify(seatService).releaseSeat(SEAT_ID);
        verify(waitingService).notifyNext(FLIGHT_ID);
        verify(inventoryService).restore(SEGMENT_ID);
        verify(orderMapper).update(any(), any(UpdateWrapper.class));
    }

    @Test
    @DisplayName("座位被占用：seat SOLD 但存在其他活跃订单，抛 SeatConflictException")
    void cancelOrder_seatOccupied_throwsConflict() {
        Order order = pendingOrder();
        given(orderMapper.selectById(ORDER_ID)).willReturn(order);
        given(seatMapper.selectById(SEAT_ID)).willReturn(seat(Seat.STATUS_SOLD));

        // 存在另一个活跃订单占用同一座位
        Order conflict = new Order();
        conflict.setId(999L);
        conflict.setSeatId(SEAT_ID);
        conflict.setStatus("PENDING");
        given(orderMapper.selectOne(any(LambdaQueryWrapper.class))).willReturn(conflict);

        SeatConflictException ex = assertThrows(SeatConflictException.class,
                () -> orderService.cancelOrder(ORDER_ID, USER_ID));

        assertThat(ex.getConflictType()).isEqualTo("SEAT_OCCUPIED");
        assertThat(ex.getCurrentOrderId()).isEqualTo(999L);
        // 座位不应被释放
        verify(seatService, never()).releaseSeat(anyLong());
        verify(orderMapper, never()).update(any(), any(UpdateWrapper.class));
    }

    @Test
    @DisplayName("座位已释放：seat.status=AVAILABLE，按现有逻辑正常取消")
    void cancelOrder_seatAlreadyReleased_stillCancels() {
        Order order = pendingOrder();
        given(orderMapper.selectById(ORDER_ID)).willReturn(order);
        given(seatMapper.selectById(SEAT_ID)).willReturn(seat(Seat.STATUS_AVAILABLE));
        given(orderStateMachine.transition("PENDING", OrderEvent.CANCEL)).willReturn("CANCELLED");
        given(orderMapper.update(any(), any(UpdateWrapper.class))).willReturn(1);

        orderService.cancelOrder(ORDER_ID, USER_ID);

        // 座位已是 AVAILABLE，releaseSeat 仍被调用（幂等释放，现有逻辑不变）
        verify(seatService).releaseSeat(SEAT_ID);
        verify(orderMapper).update(any(), any(UpdateWrapper.class));
    }
}