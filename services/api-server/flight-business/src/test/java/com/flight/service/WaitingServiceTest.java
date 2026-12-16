package com.flight.service;

import com.flight.config.WaitlistProperties;
import com.flight.entity.Flight;
import com.flight.entity.Seat;
import com.flight.entity.WaitingQueue;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.FlightSeatSummaryMapper;
import com.flight.mapper.SeatMapper;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("WaitingService Unit Tests")
class WaitingServiceTest {

    @Mock
    private WaitingQueueMapper waitingQueueMapper;

    @Mock
    private FlightMapper flightMapper;

    @Mock
    private FlightSeatSummaryMapper flightSeatSummaryMapper;

    @Mock
    private SeatMapper seatMapper;

    @Mock
    private AirportMapper airportMapper;

    @Mock
    private SeatService seatService;

    @Mock
    private WaitlistProperties waitlistProperties;

    @Mock
    private PushService pushService;

    @Mock
    private NotificationService notificationService;

    @InjectMocks
    private WaitingService waitingService;

    private static final Long USER_ID = 100L;
    private static final Long FLIGHT_ID = 1L;
    private static final Long CABIN_CLASS_ID = 10L;
    private static final Long QUEUE_ID = 50L;

    @BeforeEach
    void setUp() {
        // WaitlistProperties 默认值与 application.yml 中 waitlist.* 默认值保持一致
        given(waitlistProperties.getMaxQueueSize()).willReturn(50);
        given(waitlistProperties.getDefaultTimeoutMinutes()).willReturn(30);
        // 初始化事务同步上下文（notifyNext 中 registerSynchronization 需要）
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

    private Flight createFlight(Long id) {
        Flight flight = new Flight();
        flight.setId(id);
        flight.setFlightNo("MU1234");
        flight.setStatus("NORMAL");
        flight.setDepartureTime(LocalDateTime.now().plusDays(7));
        flight.setArrivalTime(LocalDateTime.now().plusDays(7).plusHours(3));
        return flight;
    }

    private WaitingQueue createQueue(Long id, Long flightId, Long userId, String status) {
        WaitingQueue wq = new WaitingQueue();
        wq.setId(id);
        wq.setFlightId(flightId);
        wq.setUserId(userId);
        wq.setCabinClassId(CABIN_CLASS_ID);
        wq.setStatus(status);
        wq.setPosition(1);
        wq.setCreatedAt(LocalDateTime.now());
        return wq;
    }

    // ------------------------------------------------------------------
    // joinQueue tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Should join waiting queue successfully")
    void joinQueue_success() {
        // Given
        Flight flight = createFlight(FLIGHT_ID);

        given(flightMapper.selectById(FLIGHT_ID)).willReturn(flight);
        given(waitingQueueMapper.selectCount(any())).willReturn(0L, 0L, 0L); // 队列大小=0, 无重复, 0 existing
        given(waitingQueueMapper.insert(any())).willAnswer(invocation -> {
            WaitingQueue wq = invocation.getArgument(0);
            wq.setId(QUEUE_ID);
            return 1;
        });

        // When
        WaitingQueue result = waitingService.joinQueue(FLIGHT_ID, USER_ID, CABIN_CLASS_ID);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getFlightId()).isEqualTo(FLIGHT_ID);
        assertThat(result.getUserId()).isEqualTo(USER_ID);
        assertThat(result.getCabinClassId()).isEqualTo(CABIN_CLASS_ID);
        assertThat(result.getStatus()).isEqualTo("WAITING");
        assertThat(result.getPosition()).isEqualTo(1);
        assertThat(result.getCreatedAt()).isNotNull();

        verify(waitingQueueMapper).insert(any(WaitingQueue.class));
    }

    @Test
    @DisplayName("Should set correct queue position")
    void joinQueue_positionCalculation() {
        // Given
        Flight flight = createFlight(FLIGHT_ID);

        given(flightMapper.selectById(FLIGHT_ID)).willReturn(flight);
        given(waitingQueueMapper.selectCount(any())).willReturn(0L, 0L, 5L); // 队列大小=0, 无重复, 5 existing
        given(waitingQueueMapper.insert(any())).willReturn(1);

        // When
        WaitingQueue result = waitingService.joinQueue(FLIGHT_ID, USER_ID, CABIN_CLASS_ID);

        // Then
        assertThat(result.getPosition()).isEqualTo(6); // 5 existing + 1
    }

    @Test
    @DisplayName("Should throw when user already in queue for this flight")
    void joinQueue_duplicate() {
        // Given
        Flight flight = createFlight(FLIGHT_ID);

        given(flightMapper.selectById(FLIGHT_ID)).willReturn(flight);
        given(waitingQueueMapper.selectCount(any())).willReturn(0L, 1L); // 队列大小=0, 已在队列中

        // When & Then
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> waitingService.joinQueue(FLIGHT_ID, USER_ID, CABIN_CLASS_ID));
        assertThat(ex.getMessage()).contains("您已在该航班的候补队列中");

        verify(waitingQueueMapper, never()).insert(any());
    }

    @Test
    @DisplayName("Should throw when flight does not exist")
    void joinQueue_flightNotFound() {
        // Given
        given(flightMapper.selectById(999L)).willReturn(null);

        // When & Then
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> waitingService.joinQueue(999L, USER_ID, CABIN_CLASS_ID));
        assertThat(ex.getMessage()).contains("航班不存在");

        verify(waitingQueueMapper, never()).insert(any());
    }

    // ------------------------------------------------------------------
    // myQueue tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Should return user's waiting queue entries")
    void myQueue() {
        // Given
        WaitingQueue wq1 = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "WAITING");
        WaitingQueue wq2 = createQueue(51L, 2L, USER_ID, "NOTIFIED");

        given(waitingQueueMapper.selectList(any())).willReturn(List.of(wq1, wq2));

        // When
        List<WaitingQueue> result = waitingService.myQueue(USER_ID);

        // Then
        assertThat(result).hasSize(2);
        assertThat(result.get(0).getUserId()).isEqualTo(USER_ID);
        assertThat(result.get(1).getUserId()).isEqualTo(USER_ID);
    }

    @Test
    @DisplayName("Should return empty list when user has no queue entries")
    void myQueue_empty() {
        // Given
        given(waitingQueueMapper.selectList(any())).willReturn(List.of());

        // When
        List<WaitingQueue> result = waitingService.myQueue(999L);

        // Then
        assertThat(result).isEmpty();
    }

    // ------------------------------------------------------------------
    // myStatus tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Should return queue status for a specific flight")
    void myStatus() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "WAITING");

        given(waitingQueueMapper.selectOne(any())).willReturn(wq);

        // When
        WaitingQueue result = waitingService.myStatus(USER_ID, FLIGHT_ID);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getStatus()).isEqualTo("WAITING");
        assertThat(result.getFlightId()).isEqualTo(FLIGHT_ID);
    }

    @Test
    @DisplayName("Should return null when user is not in queue for the flight")
    void myStatus_notInQueue() {
        // Given
        given(waitingQueueMapper.selectOne(any())).willReturn(null);

        // When
        WaitingQueue result = waitingService.myStatus(USER_ID, FLIGHT_ID);

        // Then
        assertThat(result).isNull();
    }

    // ------------------------------------------------------------------
    // cancelQueue tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Should cancel queue entry successfully")
    void cancelQueue_success() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "WAITING");

        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When
        waitingService.cancelQueue(QUEUE_ID, USER_ID);

        // Then
        ArgumentCaptor<WaitingQueue> captor = ArgumentCaptor.forClass(WaitingQueue.class);
        verify(waitingQueueMapper).updateById(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("EXPIRED");
    }

    @Test
    @DisplayName("Should throw when cancelling another user's queue entry")
    void cancelQueue_wrongUser() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, 999L, "WAITING"); // different user

        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When & Then
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> waitingService.cancelQueue(QUEUE_ID, USER_ID));
        assertThat(ex.getMessage()).contains("候补记录不存在");

        verify(waitingQueueMapper, never()).updateById(any());
    }

    @Test
    @DisplayName("Should throw when queue entry does not exist")
    void cancelQueue_notFound() {
        // Given
        given(waitingQueueMapper.selectById(999L)).willReturn(null);

        // When & Then
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> waitingService.cancelQueue(999L, USER_ID));
        assertThat(ex.getMessage()).contains("候补记录不存在");

        verify(waitingQueueMapper, never()).updateById(any());
    }

    @Test
    @DisplayName("Should throw when queue is already expired")
    void cancelQueue_alreadyExpired() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "EXPIRED");

        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When & Then
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> waitingService.cancelQueue(QUEUE_ID, USER_ID));
        assertThat(ex.getMessage()).contains("当前状态不允许取消");

        verify(waitingQueueMapper, never()).updateById(any());
    }

    @Test
    @DisplayName("Should throw when queue entry is already notified")
    void cancelQueue_alreadyNotified() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "NOTIFIED");

        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When & Then
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> waitingService.cancelQueue(QUEUE_ID, USER_ID));
        assertThat(ex.getMessage()).contains("当前状态不允许取消");

        verify(waitingQueueMapper, never()).updateById(any());
    }

    // ------------------------------------------------------------------
    // notifyNext tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Should notify next person in waiting queue")
    void notifyNext() {
        // Given
        WaitingQueue next = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "WAITING");
        next.setPosition(1);

        given(waitingQueueMapper.selectOne(any())).willReturn(next);

        // 业务代码 notifyNext 会先 selectOne 一个 AVAILABLE 座位作为预留，再 lockSeat
        Seat reservedSeat = new Seat();
        reservedSeat.setId(20L);
        reservedSeat.setFlightId(FLIGHT_ID);
        reservedSeat.setSeatNo("A1");
        reservedSeat.setStatus(Seat.STATUS_AVAILABLE);
        given(seatMapper.selectOne(any())).willReturn(reservedSeat);

        // lockSeat 返回 1 表示锁定成功
        given(seatService.lockSeat(anyLong(), any())).willReturn(1);

        // notifyNext 还会查询航班信息以组装通知内容
        given(flightMapper.selectById(FLIGHT_ID)).willReturn(createFlight(FLIGHT_ID));

        // When
        waitingService.notifyNext(FLIGHT_ID);

        // Then
        ArgumentCaptor<WaitingQueue> captor = ArgumentCaptor.forClass(WaitingQueue.class);
        verify(waitingQueueMapper).updateById(captor.capture());

        WaitingQueue updated = captor.getValue();
        assertThat(updated.getStatus()).isEqualTo("NOTIFIED");
        assertThat(updated.getNotifiedAt()).isNotNull();
        assertThat(updated.getExpireAt()).isNotNull();
    }

    @Test
    @DisplayName("Should do nothing when queue is empty for notifyNext")
    void notifyNext_emptyQueue() {
        // Given
        given(waitingQueueMapper.selectOne(any())).willReturn(null);

        // When
        waitingService.notifyNext(FLIGHT_ID);

        // Then
        verify(waitingQueueMapper, never()).updateById(any());
    }

    // ------------------------------------------------------------------
    // verifyNotification tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Should return true when notification is within valid time window")
    void verifyNotification_valid() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "NOTIFIED");
        wq.setNotifiedAt(LocalDateTime.now().minusMinutes(5));
        wq.setExpireAt(LocalDateTime.now().plusMinutes(25)); // still valid

        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When
        boolean result = waitingService.verifyNotification(QUEUE_ID, USER_ID);

        // Then
        assertThat(result).isTrue();
    }

    @Test
    @DisplayName("Should return false when notification has expired")
    void verifyNotification_expired() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "NOTIFIED");
        wq.setNotifiedAt(LocalDateTime.now().minusMinutes(60));
        wq.setExpireAt(LocalDateTime.now().minusMinutes(30)); // already expired

        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When
        boolean result = waitingService.verifyNotification(QUEUE_ID, USER_ID);

        // Then
        assertThat(result).isFalse();
    }

    @Test
    @DisplayName("Should return false for wrong user")
    void verifyNotification_wrongUser() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, 999L, "NOTIFIED");
        wq.setNotifiedAt(LocalDateTime.now().minusMinutes(5));
        wq.setExpireAt(LocalDateTime.now().plusMinutes(25));

        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When
        boolean result = waitingService.verifyNotification(QUEUE_ID, USER_ID);

        // Then
        assertThat(result).isFalse();
    }

    @Test
    @DisplayName("Should return false when notification not found")
    void verifyNotification_notFound() {
        // Given
        given(waitingQueueMapper.selectById(999L)).willReturn(null);

        // When
        boolean result = waitingService.verifyNotification(999L, USER_ID);

        // Then
        assertThat(result).isFalse();
    }

    @Test
    @DisplayName("Should return false when status is not NOTIFIED")
    void verifyNotification_wrongStatus() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "WAITING");

        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When
        boolean result = waitingService.verifyNotification(QUEUE_ID, USER_ID);

        // Then
        assertThat(result).isFalse();
    }

    @Test
    @DisplayName("Should return false when expireAt is null")
    void verifyNotification_noExpireAt() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "NOTIFIED");
        wq.setNotifiedAt(LocalDateTime.now().minusMinutes(5));
        wq.setExpireAt(null);

        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When
        boolean result = waitingService.verifyNotification(QUEUE_ID, USER_ID);

        // Then
        assertThat(result).isFalse();
    }

    // ------------------------------------------------------------------
    // V8.0: getAllWaitlistStatus tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("getAllWaitlistStatus: 返回 2 条候补记录（WAITING + NOTIFIED），enrich 后字段完整")
    void getAllWaitlistStatus_success() {
        // Given: wq1 为 WAITING（position=2，前方 1 人），wq2 为 NOTIFIED（position=1，前方 0 人）
        WaitingQueue wq1 = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "WAITING");
        wq1.setPosition(2);
        WaitingQueue wq2 = createQueue(51L, 2L, USER_ID, "NOTIFIED");
        wq2.setPosition(1);
        wq2.setNotifiedAt(LocalDateTime.now().minusMinutes(5));
        wq2.setExpireAt(LocalDateTime.now().plusMinutes(25));

        Flight flight1 = createFlight(FLIGHT_ID);
        Flight flight2 = createFlight(2L);

        given(waitingQueueMapper.selectList(any())).willReturn(List.of(wq1, wq2));
        given(flightMapper.selectBatchIds(anyCollection())).willReturn(List.of(flight1, flight2));
        // 第一次 selectCount 对应 wq1（前方 1 人），第二次对应 wq2（前方 0 人）
        given(waitingQueueMapper.selectCount(any())).willReturn(1L, 0L);

        // 业务代码 getAllWaitlistStatus 会批量查询机场、座位余票汇总、预留座位信息
        given(airportMapper.selectBatchIds(anyCollection())).willReturn(Collections.emptyList());
        given(flightSeatSummaryMapper.selectByFlightIds(anyCollection())).willReturn(Collections.emptyList());
        given(seatMapper.selectBatchIds(anyCollection())).willReturn(Collections.emptyList());

        // When
        List<Map<String, Object>> result = waitingService.getAllWaitlistStatus(USER_ID);

        // Then
        assertThat(result).hasSize(2);

        Map<String, Object> first = result.get(0);
        assertThat(first).containsKeys("flightNo", "waitingAhead", "estimatedWaitHours");
        assertThat(first.get("flightNo")).isEqualTo("MU1234");
        assertThat(first.get("waitingAhead")).isEqualTo(1);
        assertThat(first.get("estimatedWaitHours")).isEqualTo(1);

        Map<String, Object> second = result.get(1);
        // NOTIFIED 状态应包含 remainingSeconds
        assertThat(second).containsKey("remainingSeconds");
        assertThat(second.get("remainingSeconds")).isInstanceOf(Long.class);
        assertThat((Long) second.get("remainingSeconds")).isPositive();
    }

    @Test
    @DisplayName("getAllWaitlistStatus: 用户无候补记录时返回空列表")
    void getAllWaitlistStatus_empty() {
        // Given
        given(waitingQueueMapper.selectList(any())).willReturn(List.of());

        // When
        List<Map<String, Object>> result = waitingService.getAllWaitlistStatus(USER_ID);

        // Then
        assertThat(result).isEmpty();
        verify(flightMapper, never()).selectBatchIds(anyCollection());
    }

    // ------------------------------------------------------------------
    // V8.0: updateTimeout tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("updateTimeout: 合法超时分钟数（60）更新成功")
    void updateTimeout_success() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "WAITING");
        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);
        given(waitingQueueMapper.updateNotifyTimeoutMinutes(QUEUE_ID, USER_ID, 60)).willReturn(1);

        // When
        int result = waitingService.updateTimeout(QUEUE_ID, USER_ID, 60);

        // Then
        assertThat(result).isEqualTo(60);
        verify(waitingQueueMapper).updateNotifyTimeoutMinutes(QUEUE_ID, USER_ID, 60);
    }

    @Test
    @DisplayName("updateTimeout: 非法超时分钟数（20）抛出 BadRequestException")
    void updateTimeout_invalidMinutes() {
        // When & Then
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> waitingService.updateTimeout(QUEUE_ID, USER_ID, 20));
        assertThat(ex.getMessage()).contains("超时时间仅支持");
        verify(waitingQueueMapper, never()).updateNotifyTimeoutMinutes(any(), any(), any());
    }

    @Test
    @DisplayName("updateTimeout: 非记录归属用户抛出 ResourceNotFoundException")
    void updateTimeout_notOwner() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, 999L, "WAITING");
        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When & Then
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> waitingService.updateTimeout(QUEUE_ID, USER_ID, 30));
        assertThat(ex.getMessage()).contains("候补记录不存在");
        verify(waitingQueueMapper, never()).updateNotifyTimeoutMinutes(any(), any(), any());
    }

    // ------------------------------------------------------------------
    // V8.0: getTimeoutMinutes tests
    // ------------------------------------------------------------------

    @Test
    @DisplayName("getTimeoutMinutes: 记录显式设置 60 分钟时返回 60")
    void getTimeoutMinutes_success() {
        // Given
        WaitingQueue wq = createQueue(QUEUE_ID, FLIGHT_ID, USER_ID, "WAITING");
        wq.setNotifyTimeoutMinutes(60);
        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(wq);

        // When
        int result = waitingService.getTimeoutMinutes(QUEUE_ID);

        // Then
        assertThat(result).isEqualTo(60);
    }

    @Test
    @DisplayName("getTimeoutMinutes: 记录不存在时返回默认值")
    void getTimeoutMinutes_notFound() {
        // Given
        given(waitingQueueMapper.selectById(QUEUE_ID)).willReturn(null);

        // When
        int result = waitingService.getTimeoutMinutes(QUEUE_ID);

        // Then
        assertThat(result).isEqualTo(30); // 来自 waitlistProperties.getDefaultTimeoutMinutes()
    }

    // ------------------------------------------------------------------
    // V8.0: joinQueue 队列已满
    // ------------------------------------------------------------------

    @Test
    @DisplayName("joinQueue: 队列已满时抛出 BadRequestException「候补队列已满」")
    void joinQueue_queueFull() {
        // Given
        Flight flight = createFlight(FLIGHT_ID);
        given(flightMapper.selectById(FLIGHT_ID)).willReturn(flight);
        // 第一次 selectCount 返回 50L（已满），后续不再调用
        given(waitingQueueMapper.selectCount(any())).willReturn(50L);

        // When & Then
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> waitingService.joinQueue(FLIGHT_ID, USER_ID, CABIN_CLASS_ID));
        assertThat(ex.getMessage()).contains("候补队列已满");

        verify(waitingQueueMapper, never()).insert(any());
    }
}