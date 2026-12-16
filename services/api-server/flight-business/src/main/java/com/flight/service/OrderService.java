package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flight.dto.request.CreateOrderRequest;
import com.flight.dto.request.OrderSearchCondition;
import com.flight.dto.request.PassengerInfo;
import com.flight.dto.response.ChangePreviewVO;
import com.flight.dto.response.ChangeRefundVO;
import com.flight.dto.response.OrderDetailVO;
import com.flight.dto.response.OrderVO;
import com.flight.dto.response.PaymentRecordVO;
import com.flight.dto.response.PaymentVO;
import com.flight.dto.response.ValidateCouponVO;
import com.flight.entity.Airline;
import com.flight.entity.Airport;
import com.flight.entity.AuditLog;
import com.flight.entity.CabinClass;
import com.flight.entity.ChangeRefund;
import com.flight.entity.Flight;
import com.flight.entity.MilesCompensationRecord;
import com.flight.entity.Order;
import com.flight.entity.Passenger;
import com.flight.entity.PaymentRecord;
import com.flight.entity.Seat;
import com.flight.entity.User;
import com.flight.entity.WaitingQueue;
import com.flight.enums.OrderStatusEnum;
import com.flight.event.OrderCreatedEvent;
import com.flight.event.OrderPaidEvent;
import com.flight.event.RefundCompletedEvent;
import com.flight.exception.BadRequestException;
import com.flight.exception.ForbiddenException;
import com.flight.exception.OptimisticLockException;
import com.flight.exception.ResourceNotFoundException;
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
import com.flight.util.DataMaskingUtil;
import com.flight.util.HtmlEscapeUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderMapper orderMapper;
    private final OrderStateMachine orderStateMachine;
    private final FlightMapper flightMapper;
    private final SeatMapper seatMapper;
    private final AirlineMapper airlineMapper;
    private final AirportMapper airportMapper;
    private final CabinClassMapper cabinClassMapper;
    private final SeatService seatService;
    private final ChangeRefundMapper changeRefundMapper;
    private final PaymentRecordMapper paymentRecordMapper;
    private final UserMapper userMapper;
    private final WaitingService waitingService;
    private final MemberService memberService;
    private final InventoryService inventoryService;
    private final ApplicationEventPublisher eventPublisher;
    private final RedisLockService redisLockService;
    private final PiiCryptoService piiCryptoService;
    private final MilesCompensationRecordMapper milesCompensationRecordMapper;
    private final AuditLogMapper auditLogMapper;
    private final PassengerMapper passengerMapper;
    private final CouponService couponService;
    private final CacheService cacheService;
    private final OutboxPublisher outboxPublisher;
    private final WaitingQueueMapper waitingQueueMapper;

    @Autowired
    @Lazy
    private PaymentService paymentService;

    /** 变更/退款原因落库最大长度。 */
    private static final int MAX_CHANGE_REASON_LENGTH = 255;
    private static final int ORDER_NO_LENGTH = 16;
    private static final String REFUND_LOCK_PREFIX = "refund:";
    private static final long REFUND_LOCK_TIMEOUT_SECONDS = 10;
    private static final int GROUP_ID_RANDOM_RANGE = 9000;
    private static final long HOURS_24_THRESHOLD = 24;
    private static final double REFUND_FEE_RATE_2_TO_24H = 0.10;
    private static final double REFUND_FEE_RATE_UNDER_2H = 0.20;
    private static final double REFUND_FEE_RATE_AFTER_DEPARTURE = 0.50;
    private static final double CHANGE_FEE_RATE_2_TO_24H = 0.05;
    private static final double CHANGE_FEE_RATE_UNDER_2H = 0.10;
    // cache-bust: add child/infant ticket type discount
    private static final double CHILD_TICKET_RATE = 0.5;
    private static final double INFANT_TICKET_RATE = 0.1;

    /**
     * Create a new order: validate data, lock the seat with optimistic locking, generate order.
     */
    @Transactional
    public OrderVO createOrder(CreateOrderRequest request, Long userId) {
        // 协议同意校验：agreeTerms 必须显式为 true（null/false 均拒绝），符合 spec "不传 agreeTerms 返回 400"
        if (!Boolean.TRUE.equals(request.getAgreeTerms())) {
            throw new BadRequestException("请先同意服务协议");
        }
        // 联系人校验
        if (request.getContactName() == null || request.getContactName().trim().isEmpty()) {
            throw new BadRequestException("联系人姓名不能为空");
        }
        if (request.getContactPhone() == null || !request.getContactPhone().matches("^1\\d{10}$")) {
            throw new BadRequestException("联系人手机号格式错误");
        }

        // Validate flight exists
        Flight flight = flightMapper.selectById(request.getFlightId());
        if (flight == null) {
            throw new ResourceNotFoundException("航班");
        }

        // Validate flight status: reject CANCELLED, DELAYED, or already-departed flights
        if ("CANCELLED".equals(flight.getStatus())) {
            throw new BadRequestException("该航班已取消，无法预订");
        }
        if (flight.getDepartureTime() != null && flight.getDepartureTime().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("该航班已起飞，无法预订");
        }

        // Validate seat exists and belongs to this flight
        Seat seat = seatMapper.selectById(request.getSeatId());
        if (seat == null) {
            throw new ResourceNotFoundException("座位");
        }
        if (!seat.getFlightId().equals(request.getFlightId())) {
            throw new BadRequestException("座位不属于该航班");
        }
        // 座位状态检查：
        // - AVAILABLE 直接通过（普通下单）
        // - LOCKED 时查询候补记录，确认是当前用户预留的座位才放行（候补用户用自己的预留座位下单）
        // - 其他状态（SOLD/null/异常）一律拒绝
        if (seat.getStatus() == null) {
            throw new BadRequestException("座位不可售");
        }
        if (seat.getStatus() != Seat.STATUS_AVAILABLE) {
            if (seat.getStatus() != Seat.STATUS_LOCKED) {
                throw new BadRequestException("座位不可售");
            }
            // LOCKED 状态：查询当前用户是否有该座位的 NOTIFIED 预留记录
            WaitingQueue myReservation = waitingQueueMapper.selectOne(
                    new LambdaQueryWrapper<WaitingQueue>()
                            .eq(WaitingQueue::getReservedSeatId, request.getSeatId())
                            .eq(WaitingQueue::getStatus, "NOTIFIED")
                            .eq(WaitingQueue::getUserId, userId)
                            .last("LIMIT 1"));
            if (myReservation == null) {
                throw new BadRequestException("座位不可售");
            }
            // 命中预留记录，放行（这是我的预留座位）
        }

        // 使用分段库存扣减
        CabinClass cabin = cabinClassMapper.selectById(seat.getCabinClassId());
        if (cabin == null) {
            throw new ResourceNotFoundException("舱位");
        }

        // Redis 预扣：检查库存是否充足
        int redisInv = inventoryService.getRedisInventory(request.getFlightId(), cabin.getId());
        if (redisInv <= 0) {
            throw new BadRequestException("库存不足");
        }

        // 分段扣减（乐观锁）
        Long segmentId = inventoryService.tryDeduct(request.getFlightId(), cabin.getId());
        if (segmentId == null) {
            throw new BadRequestException("座位已被抢购");
        }

        // 标记座位为 SOLD — check return value to prevent phantom orders
        // 前置检查：若该座位已被某 NOTIFIED 候补用户预留且非当前下单用户，拒绝下单。
        // 候补用户使用自己的预留座位下单时 userId 匹配，允许通过。
        WaitingQueue reservedByOther = waitingQueueMapper.selectOne(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getReservedSeatId, request.getSeatId())
                        .eq(WaitingQueue::getStatus, "NOTIFIED")
                        .last("LIMIT 1"));
        if (reservedByOther != null && !reservedByOther.getUserId().equals(userId)) {
            throw new BadRequestException("该座位已为候补用户预留，请选择其他座位");
        }
        int locked = seatService.lockSeat(request.getSeatId(), "SOLD");
        if (locked == 0) {
            throw new OptimisticLockException("座位已被其他用户预订，请刷新后重试");
        }

        // 会员折扣
        User user = memberService.getMemberInfo(userId);
        String memberLevel = user != null && user.getMemberLevel() != null ? user.getMemberLevel() : "BRONZE";
        BigDecimal discountRate = BigDecimal.valueOf(MemberService.getDiscountRate(memberLevel));
        BigDecimal originalFare = seat.getPrice();
        // Apply ticket-type discount first (CHILD 50%, INFANT 10%), then member discount
        BigDecimal fare = applyTicketTypeDiscount(request.getTicketType(), originalFare);
        BigDecimal ticketTypeDiscount = originalFare.subtract(fare);
        BigDecimal memberDiscount = fare.multiply(discountRate).setScale(2, RoundingMode.HALF_UP);

        // 优惠券抵扣
        BigDecimal couponAmount = BigDecimal.ZERO;
        Long couponId = null;
        if (request.getCouponCode() != null && !request.getCouponCode().isEmpty()) {
            ValidateCouponVO vc = couponService.validateCoupon(userId, request.getCouponCode(),
                    request.getFlightId(), fare);
            if (vc.isValid()) {
                couponAmount = vc.getDiscountAmount() != null ? vc.getDiscountAmount() : BigDecimal.ZERO;
                couponId = vc.getCouponId();
            } else {
                // 优惠券校验失败：抛出 CONFLICT 而非静默降级为无券订单。
                // 并发场景下，先到请求的 validateAndLock 会将 user_coupons.status 置为 USED，
                // 后到请求的 validateCoupon 检测到 UNUSED 行数为 0 → 校验失败 → 抛 409，
                // 确保 spec "并发使用同一优惠券，仅一笔成功，另一笔返回 409"。
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "优惠券不可用: " + (vc.getReason() != null ? vc.getReason() : "未知原因"));
            }
        }
        BigDecimal finalPrice = fare.subtract(memberDiscount).subtract(couponAmount).max(BigDecimal.ZERO);

        // 校验常用乘客归属与儿童/婴儿关联成人
        assertOwnedPassenger(request.getPassengerId(), userId);
        validateTicketLinkage(request.getTicketType(), request.getLinkedAdultId(), request.getPassengerId(), null, userId);

        // Generate order number: UUID without dashes, first 16 chars, uppercase
        String orderNo = UUID.randomUUID().toString().replace("-", "").substring(0, ORDER_NO_LENGTH).toUpperCase(Locale.ROOT);

        Order order = new Order();
        order.setOrderNo(orderNo);
        order.setUserId(userId);
        order.setFlightId(request.getFlightId());
        order.setSeatId(request.getSeatId());
        order.setSegmentId(segmentId);
        order.setPassengerName(request.getPassengerName());
        order.setPassengerIdCard(request.getPassengerIdCard());
        order.setPassengerPhone(request.getPassengerPhone());
        order.setTicketType(request.getTicketType() != null ? request.getTicketType() : "ADULT");
        order.setLinkedAdultId(request.getLinkedAdultId());
        order.setContactName(request.getContactName());
        order.setContactPhone(request.getContactPhone());
        order.setContactEmail(request.getContactEmail());
        order.setCouponId(couponId);
        order.setCouponAmount(couponAmount);
        order.setOriginalPrice(originalFare);
        order.setDiscount(memberDiscount.add(couponAmount).add(ticketTypeDiscount));
        order.setTicketTypeDiscount(ticketTypeDiscount);
        // V71 拆分语义：paid_amount = 本单实付，ticket_value = 票面价（座位价）
        order.setPaidAmount(finalPrice);
        order.setTicketValue(originalFare);
        order.setStatus("PENDING");
        order.setCreatedAt(LocalDateTime.now());

        orderMapper.insert(order);

        // 优惠券原子扣减：失败时 @Transactional 自动回滚订单插入
        if (couponId != null) {
            couponService.validateAndLock(userId, couponId, order.getId());
        }

        // 标记候补记录为 BOOKED（如用户走的是候补流程）
        // 查询条件扩展为 WAITING + NOTIFIED：避免 notifyNext 时序问题导致漏更新
        // （候补记录可能仍是 WAITING 状态时用户已主动下单）
        try {
            List<WaitingQueue> activeWaitlists = waitingQueueMapper.selectList(
                    new LambdaQueryWrapper<WaitingQueue>()
                            .eq(WaitingQueue::getFlightId, request.getFlightId())
                            .eq(WaitingQueue::getUserId, userId)
                            .in(WaitingQueue::getStatus, List.of("WAITING", "NOTIFIED")));
            for (WaitingQueue wq : activeWaitlists) {
                wq.setStatus("BOOKED");
                waitingQueueMapper.updateById(wq);
            }
            if (!activeWaitlists.isEmpty()) {
                log.info("Marked {} waitlist record(s) as BOOKED for userId={} flightId={}",
                        activeWaitlists.size(), userId, request.getFlightId());
            }
        } catch (Exception e) {
            log.warn("Failed to mark waitlist as BOOKED for userId={} flightId={}: {}",
                    userId, request.getFlightId(), e.getMessage());
        }

        OrderVO vo = toOrderVO(order);
        eventPublisher.publishEvent(new OrderCreatedEvent(userId,
                Collections.singletonList(vo), request.getFlightId()));

        // 事务提交后清除搜索缓存（余票/座位布局/航线）
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                cacheService.evictFlightRelatedCache(request.getFlightId());
            }
        });
        return vo;
    }

    /**
     * Create orders for multiple passengers (group booking).
     * If passengers list is empty, falls back to single-passenger mode.
     * <p>
     * Each passenger in the list must carry their own {@code seatId}.
     * Every passenger's seat is independently validated, locked, and
     * inventory-deducted.  All orders share a single {@code groupOrderNo}
     * and {@code groupId}, and the same member discount rate.
     * <p>
     * Duplicate seat detection: seats within the same batch must be unique
     * across all passengers.  An error is thrown before any seat is locked.
     */
    @Transactional
    public List<OrderVO> createOrders(CreateOrderRequest request, Long userId) {
        // Validate flight exists
        Flight flight = flightMapper.selectById(request.getFlightId());
        if (flight == null) {
            throw new ResourceNotFoundException("航班");
        }

        // Validate flight status: reject CANCELLED or already-departed flights
        // (mirrors createOrder single-path guard; missing here let batch bypass it)
        // fix-batch-order-flight-status
        if ("CANCELLED".equals(flight.getStatus())) {
            throw new BadRequestException("该航班已取消，无法预订");
        }
        if (flight.getDepartureTime() != null && flight.getDepartureTime().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("该航班已起飞，无法预订");
        }

        if (request.getPassengers() == null || request.getPassengers().isEmpty()) {
            // Single-passenger fallback: validate required legacy fields
            if (request.getPassengerName() == null || request.getPassengerName().isBlank()) {
                throw new BadRequestException("乘客姓名不能为空");
            }
            if (request.getPassengerIdCard() == null || request.getPassengerIdCard().isBlank()) {
                throw new BadRequestException("身份证号不能为空");
            }
            if (request.getSeatId() == null) {
                throw new BadRequestException("座位ID不能为空");
            }
            return Collections.singletonList(createOrder(request, userId));
        }

        validateBatchBookingRequest(request);
        // Seat-duplicate validation: same seatId must not appear twice in the batch
        validateUniqueSeats(request.getPassengers());

        // Generate group identifiers
        String groupOrderNo = UUID.randomUUID().toString().replace("-", "").substring(0, ORDER_NO_LENGTH).toUpperCase(Locale.ROOT);
        String groupId = generateGroupId();

        List<OrderVO> results = new ArrayList<>();

        // Member discount — computed once for the whole group
        User user = memberService.getMemberInfo(userId);
        String memberLevel = user != null && user.getMemberLevel() != null ? user.getMemberLevel() : "BRONZE";
        BigDecimal discountRate = BigDecimal.valueOf(MemberService.getDiscountRate(memberLevel));

        // 优惠券抵扣：团购共享同一优惠券，仅首单记录 couponAmount，仅扣减一次
        Long couponId = null;
        boolean couponValidated = false;
        Long firstOrderId = null;

        for (PassengerInfo p : request.getPassengers()) {
            Long seatId = p.getSeatId();

            // Validate frequent-passenger ownership and child/infant linkage before any seat ops
            assertOwnedPassenger(p.getPassengerId(), userId);
            validateTicketLinkage(p.getTicketType(), p.getLinkedAdultId(), p.getPassengerId(), request.getPassengers(), userId);

            // Validate seat exists and belongs to this flight
            Seat seat = seatMapper.selectById(seatId);
            if (seat == null) {
                throw new ResourceNotFoundException("座位");
            }
            assertSeatBookable(seat, p, userId, request.getFlightId());

            // Lock this passenger's seat
            assertSeatNotReservedByOther(seatId, userId, p, seat.getSeatNo());
            int affected = seatService.lockSeat(seatId, "SOLD");
            if (affected == 0) {
                throw new BadRequestException("乘客 " + p.getName() + " 的座位 " + seat.getSeatNo() + " 已被抢购");
            }

            // Deduct inventory for this passenger's cabin
            Long segmentId = deductInventoryOrThrow(request.getFlightId(), seat.getCabinClassId(), p);

            // Build and insert the order with ticket-type + member discount applied
            BigDecimal originalFare = seat.getPrice();
            // Apply ticket-type discount first (CHILD 50%, INFANT 10%), then member discount
            BigDecimal fare = applyTicketTypeDiscount(p.getTicketType(), originalFare);
            BigDecimal ticketTypeDiscount = originalFare.subtract(fare);
            BigDecimal memberDiscount = fare.multiply(discountRate).setScale(2, RoundingMode.HALF_UP);

            // 首单时校验优惠券（基于首单票价），后续子单共享 couponId 但 couponAmount=0
            BigDecimal orderCouponAmount = BigDecimal.ZERO;
            if (!couponValidated) {
                couponValidated = true;
                if (request.getCouponCode() != null && !request.getCouponCode().isEmpty()) {
                    ValidateCouponVO vc = couponService.validateCoupon(userId, request.getCouponCode(),
                            request.getFlightId(), fare);
                    if (vc.isValid()) {
                        orderCouponAmount = vc.getDiscountAmount() != null ? vc.getDiscountAmount() : BigDecimal.ZERO;
                        couponId = vc.getCouponId();
                    } else {
                        // 优惠券校验失败：抛出 CONFLICT 而非静默降级，与单订单逻辑保持一致
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "优惠券不可用: " + (vc.getReason() != null ? vc.getReason() : "未知原因"));
                    }
                }
            }

            BigDecimal finalPrice = fare.subtract(memberDiscount).subtract(orderCouponAmount).max(BigDecimal.ZERO);
            Order order = new Order();
            order.setOrderNo(UUID.randomUUID().toString().replace("-", "").substring(0, ORDER_NO_LENGTH).toUpperCase(Locale.ROOT));
            order.setUserId(userId);
            order.setFlightId(request.getFlightId());
            order.setSeatId(seatId);
            order.setSegmentId(segmentId);
            order.setPassengerName(p.getName());
            order.setPassengerIdCard(p.getIdCard());
            order.setPassengerPhone(p.getPhone());
            order.setTicketType(p.getTicketType() != null ? p.getTicketType() : "ADULT");
            order.setLinkedAdultId(p.getLinkedAdultId());
            order.setContactName(request.getContactName());
            order.setContactPhone(request.getContactPhone());
            order.setContactEmail(request.getContactEmail());
            order.setCouponId(couponId);
            order.setCouponAmount(orderCouponAmount);
            order.setOriginalPrice(originalFare);
            order.setDiscount(memberDiscount.add(orderCouponAmount).add(ticketTypeDiscount));
            order.setTicketTypeDiscount(ticketTypeDiscount);
            // V71 拆分语义：paid_amount = 本单实付，ticket_value = 票面价（座位价）
            order.setPaidAmount(finalPrice);
            order.setTicketValue(originalFare);
            order.setStatus("PENDING");
            order.setGroupOrderNo(groupOrderNo);
            order.setGroupId(groupId);
            order.setCreatedAt(LocalDateTime.now());
            orderMapper.insert(order);
            if (firstOrderId == null) {
                firstOrderId = order.getId();
            }
            results.add(toOrderVO(order));
        }

        markWaitlistAsBooked(request.getFlightId(), userId);

        // 优惠券原子扣减：团购仅扣减一次（关联首单），失败时 @Transactional 自动回滚所有订单
        if (couponId != null && firstOrderId != null) {
            couponService.validateAndLock(userId, couponId, firstOrderId);
        }

        // 仅在组内首单填充 passengerCount（需求文档要求"仅首单填充"）
        if (!results.isEmpty()) {
            results.get(0).setPassengerCount(results.size());
        }

        eventPublisher.publishEvent(new OrderCreatedEvent(userId, results, request.getFlightId()));

        // 事务提交后清除搜索缓存（团购下单仅涉及单一 flightId）
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                cacheService.evictFlightRelatedCache(request.getFlightId());
            }
        });
        return results;
    }

    /** 校验团购下单的协议同意与联系人信息。 */
    private void validateBatchBookingRequest(CreateOrderRequest request) {
        // 协议同意校验：agreeTerms 必须显式为 true（null/false 均拒绝）
        if (!Boolean.TRUE.equals(request.getAgreeTerms())) {
            throw new BadRequestException("请先同意服务协议");
        }
        // 联系人校验
        if (request.getContactName() == null || request.getContactName().trim().isEmpty()) {
            throw new BadRequestException("联系人姓名不能为空");
        }
        if (request.getContactPhone() == null || !request.getContactPhone().matches("^1\\d{10}$")) {
            throw new BadRequestException("联系人手机号格式错误");
        }
    }

    /** 校验座位属于该航班且当前可售（含“我的候补预留”放行规则）。 */
    private void assertSeatBookable(Seat seat, PassengerInfo p, Long userId, Long flightId) {
        if (!seat.getFlightId().equals(flightId)) {
            throw new BadRequestException("乘客 " + p.getName() + " 的座位不属于该航班");
        }
        if (seat.getStatus() == null) {
            throw new BadRequestException("乘客 " + p.getName() + " 的座位 " + seat.getSeatNo() + " 不可售");
        }
        if (seat.getStatus() == Seat.STATUS_AVAILABLE) {
            return;
        }
        // LOCKED 座位：若为当前用户候补预留则放行（与单订单 createOrder 逻辑一致）
        // fix-batch-order-reserved-seat：补齐 fix-waitlist-cannot-book-reserved-seat 遗漏的批量下单路径
        if (seat.getStatus() != Seat.STATUS_LOCKED) {
            throw new BadRequestException("乘客 " + p.getName() + " 的座位 " + seat.getSeatNo() + " 不可售");
        }
        WaitingQueue myReservation = waitingQueueMapper.selectOne(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getReservedSeatId, seat.getId())
                        .eq(WaitingQueue::getStatus, "NOTIFIED")
                        .eq(WaitingQueue::getUserId, userId)
                        .last("LIMIT 1"));
        if (myReservation == null) {
            throw new BadRequestException("乘客 " + p.getName() + " 的座位 " + seat.getSeatNo() + " 不可售");
        }
    }

    /** 前置检查：座位已被某 NOTIFIED 候补用户预留且非当前下单用户时拒绝下单。 */
    private void assertSeatNotReservedByOther(Long seatId, Long userId, PassengerInfo p, String seatNo) {
        WaitingQueue reservedByOther = waitingQueueMapper.selectOne(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getReservedSeatId, seatId)
                        .eq(WaitingQueue::getStatus, "NOTIFIED")
                        .last("LIMIT 1"));
        if (reservedByOther != null && !reservedByOther.getUserId().equals(userId)) {
            throw new BadRequestException("乘客 " + p.getName() + " 的座位 " + seatNo + " 已为候补用户预留，请选择其他座位");
        }
    }

    /** 扣减该乘客舱位库存，返回航段 ID；库存不可用时抛业务异常。 */
    private Long deductInventoryOrThrow(Long flightId, Long cabinClassId, PassengerInfo p) {
        CabinClass cabin = cabinClassMapper.selectById(cabinClassId);
        if (cabin == null) {
            throw new ResourceNotFoundException("舱位");
        }
        int redisInv = inventoryService.getRedisInventory(flightId, cabin.getId());
        if (redisInv <= 0) {
            throw new BadRequestException("乘客 " + p.getName() + " 的舱位库存不足");
        }
        Long segmentId = inventoryService.tryDeduct(flightId, cabin.getId());
        if (segmentId == null) {
            throw new BadRequestException("乘客 " + p.getName() + " 的座位已被抢购（库存扣减失败）");
        }
        return segmentId;
    }

    /** 下单成功后把该用户在该航班上的候补记录标记为 BOOKED（best-effort）。 */
    private void markWaitlistAsBooked(Long flightId, Long userId) {
        // 标记候补记录为 BOOKED（如用户走的是候补流程）
        // fix-batch-order-mark-waitlist-booked：补齐 close-waitlist-notified-loop 遗漏的 createOrders 路径
        try {
            List<WaitingQueue> activeWaitlists = waitingQueueMapper.selectList(
                    new LambdaQueryWrapper<WaitingQueue>()
                            .eq(WaitingQueue::getFlightId, flightId)
                            .eq(WaitingQueue::getUserId, userId)
                            .in(WaitingQueue::getStatus, List.of("WAITING", "NOTIFIED")));
            for (WaitingQueue wq : activeWaitlists) {
                wq.setStatus("BOOKED");
                waitingQueueMapper.updateById(wq);
            }
            if (!activeWaitlists.isEmpty()) {
                log.info("Marked {} waitlist record(s) as BOOKED for userId={} flightId={} (createOrders)",
                        activeWaitlists.size(), userId, flightId);
            }
        } catch (Exception e) {
            log.warn("Failed to mark waitlist as BOOKED for userId={} flightId={}: {}",
                    userId, flightId, e.getMessage());
        }
    }

    /**
     * Enforce the "儿童/婴儿票必须关联成人" rule for booking:
     * a CHILD/INFANT passenger must link to an ADULT passenger that belongs to the
     * same user (a saved frequent passenger, or an adult within the same booking group).
     */
    private void validateTicketLinkage(String ticketType, Long linkedAdultId, Long passengerId, List<PassengerInfo> allPassengers, Long userId) {
        String tt = ticketType != null ? ticketType : "ADULT";
        if (!"CHILD".equals(tt) && !"INFANT".equals(tt)) {
            return;
        }
        if (linkedAdultId == null) {
            throw new BadRequestException("儿童/婴儿乘客必须关联一位成人乘客");
        }
        boolean valid = false;
        Passenger adult = passengerMapper.selectById(linkedAdultId);
        if (adult != null && "ADULT".equals(adult.getTicketType()) && userId.equals(adult.getUserId())) {
            valid = true;
        }
        if (!valid && allPassengers != null) {
            valid = allPassengers.stream()
                    .anyMatch(a -> linkedAdultId.equals(a.getPassengerId()) && "ADULT".equals(a.getTicketType()));
        }
        if (!valid) {
            throw new BadRequestException("关联的成人乘客无效或不属于本人");
        }
    }

    /**
     * Verify that a selected frequent passenger belongs to the current user.
     * Prevents booking under someone else's saved passenger.
     */
    private void assertOwnedPassenger(Long passengerId, Long userId) {
        if (passengerId == null) {
            return;
        }
        Passenger p = passengerMapper.selectById(passengerId);
        if (p == null || !userId.equals(p.getUserId())) {
            throw new BadRequestException("常用乘客不存在或不属于本人");
        }
    }

    /**
     * Validate that all passengers have unique seat IDs.
     */
    private void validateUniqueSeats(List<PassengerInfo> passengers) {
        Set<Long> seenSeatIds = new HashSet<>();
        for (PassengerInfo p : passengers) {
            Long seatId = p.getSeatId();
            if (seatId == null) {
                throw new BadRequestException("乘客 " + p.getName() + " 未选择座位");
            }
            if (!seenSeatIds.add(seatId)) {
                throw new BadRequestException("座位 " + seatId + " 在本次预订中重复选择");
            }
        }
    }

    /**
     * Generate a human-readable group ID.
     * Format: GRP-{yyyyMMddHHmmss}-{4 random digits}
     */
    private String generateGroupId() {
        String timestamp = java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        int random = 1000 + ThreadLocalRandom.current().nextInt(GROUP_ID_RANDOM_RANGE); // 4-digit random
        return "GRP-" + timestamp + "-" + random;
    }

    /**
     * Check whether a refund has already been processed for the given order.
     * Returns the existing OrderVO if the order is in a terminal refund state
     * or a REFUND change_refund record already exists.
     *
     * <p>The {@code adminAudit} flag distinguishes the two call sites:
     * <ul>
     *   <li>User refund request ({@code adminAudit=false}): any existing
     *       non-CHANNEL_FAILED record short-circuits, preventing duplicate
     *       refund requests while allowing retry after a channel failure.</li>
     *   <li>Admin audit ({@code adminAudit=true}): only terminal / already
     *       audited records (APPROVED / REJECTED / REFUNDED /
     *       REFUND_REJECTED) short-circuit. A PENDING record created by the
     *       user's refund request must NOT block the admin audit — otherwise
     *       the audit logic (channel refund, status transition, mileage
     *       deduction) would never execute.</li>
     * </ul>
     */
    private OrderVO checkRefundIdempotency(Order order, boolean adminAudit) {
        if (order == null) {
            return null;
        }
        if ("REFUNDED".equals(order.getStatus()) || "REFUND_REJECTED".equals(order.getStatus())) {
            return toOrderVO(order);
        }
        ChangeRefund existing = changeRefundMapper.selectOne(
                new LambdaQueryWrapper<ChangeRefund>()
                        .eq(ChangeRefund::getOrderId, order.getId())
                        .eq(ChangeRefund::getType, "REFUND")
                        .orderByDesc(ChangeRefund::getCreatedAt)
                        .last("LIMIT 1"));
        if (existing == null) {
            return null;
        }
        if (adminAudit) {
            if (isAlreadyProcessed(existing.getStatus())) {
                log.info("退款已处理,跳过重复审核,orderId={},status={}", order.getId(), existing.getStatus());
                return toOrderVO(order);
            }
            return null;
        }
        if (!"CHANNEL_FAILED".equals(existing.getStatus())) {
            return toOrderVO(order);
        }
        return null;
    }

    /**
     * Whether a change_refund status represents a terminal / already-audited
     * state that should short-circuit a duplicate admin audit.
     */
    private boolean isAlreadyProcessed(String status) {
        return "APPROVED".equals(status)
                || "REJECTED".equals(status)
                || "REFUNDED".equals(status)
                || "REFUND_REJECTED".equals(status);
    }

    /**
     * Find the PENDING or CHANNEL_FAILED REFUND change_refund record for the given order.
     * Used by {@link #auditRefund(Long, boolean, String)} to UPDATE the
     * existing record (rather than INSERT a new one) and so avoid violating
     * the {@code uk_change_refund_order_type (order_id, type)} unique
     * constraint that was created by the user's refund request.
     * Including CHANNEL_FAILED allows admins to retry refunds whose payment
     * channel call previously failed.
     *
     * @param orderId the order id whose pending refund record is sought
     * @return the PENDING or CHANNEL_FAILED ChangeRefund record, or {@code null} if none exists
     */
    private ChangeRefund findPendingRefundRecord(Long orderId) {
        return changeRefundMapper.selectOne(
                new LambdaQueryWrapper<ChangeRefund>()
                        .eq(ChangeRefund::getOrderId, orderId)
                        .eq(ChangeRefund::getType, "REFUND")
                        .in(ChangeRefund::getStatus, "PENDING", "CHANNEL_FAILED")
                        .orderByDesc(ChangeRefund::getCreatedAt)
                        .last("LIMIT 1"));
    }

    /**
     * SubTask 9.2: 查找指定订单最新的 CHANNEL_FAILED 状态 REFUND 记录。
     * 用于用户侧退款重试路径——当上次退款因渠道失败而中断时，
     * 允许用户再次发起退款请求并重置该记录回 PENDING 状态。
     *
     * @param orderId 订单 ID
     * @return 最新的 CHANNEL_FAILED ChangeRefund 记录，若不存在返回 {@code null}
     */
    private ChangeRefund findChannelFailedRefundRecord(Long orderId) {
        return changeRefundMapper.selectOne(
                new LambdaQueryWrapper<ChangeRefund>()
                        .eq(ChangeRefund::getOrderId, orderId)
                        .eq(ChangeRefund::getType, "REFUND")
                        .eq(ChangeRefund::getStatus, "CHANNEL_FAILED")
                        .orderByDesc(ChangeRefund::getCreatedAt)
                        .last("LIMIT 1"));
    }

    /**
     * Acquire a Redis distributed lock keyed by refund:{orderId}, execute the action,
     * and return its result. The lock is released after the transaction commits
     * (if a transaction is active) or in a finally block otherwise.
     */
    private <T> T withRefundLock(Long orderId, Long userId, Supplier<T> action) {
        String lockKey = REFUND_LOCK_PREFIX + orderId;
        String lockValue = userId != null ? userId.toString() : "admin";
        boolean locked = redisLockService.tryLock(lockKey, lockValue, REFUND_LOCK_TIMEOUT_SECONDS);
        if (!locked) {
            throw new OptimisticLockException("退款请求正在处理中，请稍后重试");
        }
        boolean syncActive = TransactionSynchronizationManager.isSynchronizationActive();
        try {
            if (syncActive) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        redisLockService.unlock(lockKey, lockValue);
                    }
                });
            }
            return action.get();
        } finally {
            if (!syncActive) {
                redisLockService.unlock(lockKey, lockValue);
            }
        }
    }

    /**
     * Cancel an unpaid order: release seat, mark as CANCELLED.
     */
    @Transactional
    public OrderVO cancelOrder(Long orderId, Long userId) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new ResourceNotFoundException("订单");
        }
        if (!order.getUserId().equals(userId)) {
            throw new ForbiddenException("无权操作此订单");
        }
        if (!"PENDING".equals(order.getStatus())) {
            if ("PROCESSING".equals(order.getStatus())) {
                throw new BadRequestException("订单正在支付处理中，请等待支付完成后再操作");
            }
            throw new BadRequestException("只有未支付的订单可以取消，当前状态: " + order.getStatus());
        }

        // Release seat
        Seat seat = seatMapper.selectById(order.getSeatId());
        if (seat != null) {
            // Seat conflict pre-validation: seats 表无 order_id 列（精简 schema），
            // 故通过查询是否存在其他活跃订单（PENDING/PAID）占用该座位来判定冲突。
            if (seat.getStatus() != null && seat.getStatus() == Seat.STATUS_SOLD) {
                Order conflicting = orderMapper.selectOne(
                        new LambdaQueryWrapper<Order>()
                                .ne(Order::getId, orderId)
                                .eq(Order::getSeatId, order.getSeatId())
                                .in(Order::getStatus, "PENDING", "PAID")
                                .last("LIMIT 1"));
                if (conflicting != null) {
                    throw new SeatConflictException(
                            "座位已被其他订单占用，无法取消", conflicting.getId());
                }
            }
            seatService.releaseSeat(order.getSeatId());
            // notifyNext 使用 REQUIRES_NEW 独立事务，必须等座位释放写入提交后才能读到可用座位。
            // 若在本事务内直接调用，独立事务读不到尚未提交的座位释放结果，候补用户永远收不到通知。
            // 参照 changeOrder 的处理，把通知推迟到 afterCommit 执行。
            final Long releasedFlightId = order.getFlightId();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    waitingService.notifyNext(releasedFlightId);
                }
            });
        }

        // Restore deducted inventory segment
        if (order.getSegmentId() != null) {
            inventoryService.restore(order.getSegmentId());
        }

        // 释放优惠券
        if (order.getCouponId() != null) {
            couponService.releaseCoupon(order.getUserId(), order.getCouponId(), order.getId());
        }

        String newStatus = orderStateMachine.transition(order.getStatus(), OrderEvent.CANCEL);
        Integer oldVersion = order.getVersion();

        // Version-aware update: prevent silent overwrite of concurrent state changes
        int rows = orderMapper.update(null,
                new UpdateWrapper<Order>()
                        .eq("id", orderId)
                        .eq("version", oldVersion)
                        .set("status", newStatus)
                        .set("version", oldVersion + 1));
        if (rows == 0) {
            throw new OptimisticLockException("订单版本冲突：取消时订单已被其他操作修改");
        }

        order.setStatus(newStatus);
        order.setVersion(oldVersion + 1);

        // 事务提交后清除搜索缓存（释放座位 + 回补库存后余票变化）
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                cacheService.evictFlightRelatedCache(order.getFlightId());
            }
        });
        return toOrderVO(order);
    }

    /**
     * Pay for an order: verify ownership and status, then mark as PAID.
     */
    @Transactional
    public OrderVO payOrder(Long orderId, Long userId) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new ResourceNotFoundException("订单");
        }
        if (!order.getUserId().equals(userId)) {
            throw new ForbiddenException("无权操作此订单");
        }
        if (!"PENDING".equals(order.getStatus())) {
            throw new BadRequestException("订单状态不允许支付，当前状态: " + order.getStatus());
        }

        String newStatus = orderStateMachine.transition(order.getStatus(), OrderEvent.PAY);
        Integer oldVersion = order.getVersion();
        LocalDateTime now = LocalDateTime.now();

        // Version-aware update: prevent silent overwrite of concurrent state changes
        int rows = orderMapper.update(null,
                new UpdateWrapper<Order>()
                        .eq("id", orderId)
                        .eq("version", oldVersion)
                        .set("status", newStatus)
                        .set("paid_at", now)
                        .set("version", oldVersion + 1));
        if (rows == 0) {
            throw new OptimisticLockException("订单版本冲突：支付时订单已被其他操作修改");
        }

        // Update in-memory state for return value
        order.setStatus(newStatus);
        order.setPaidAt(now);
        order.setVersion(oldVersion + 1);

        // 添加里程（写入里程明细）
        memberService.addMiles(userId, paidAmountOf(order), order.getOrderNo());

        OrderVO paidVo = toOrderVO(order);
        eventPublisher.publishEvent(new OrderPaidEvent(userId, paidVo));
        return paidVo;
    }

    /**
     * Get all orders for the current user, ordered by creation time descending.
     */
    public List<OrderVO> getMyOrders(Long userId) {
        List<Order> orders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .orderByDesc(Order::getCreatedAt));
        // 用户端出口剥离管理员内部备注，避免通过订单接口泄露
        List<OrderVO> records = toOrderVOList(orders);
        prepareUserOrderList(records);
        return records;
    }

    /**
     * Get a paginated list of orders for the current user, ordered by creation time descending.
     *
     * @param userId the user ID
     * @param page   1-based page number
     * @param size   page size
     * @return a Page of OrderVOs with records, total, current page and size populated
     */
    public Page<OrderVO> getMyOrders(Long userId, int page, int size) {
        Page<Order> orderPage = orderMapper.selectPage(
                new Page<>(page, size),
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .orderByDesc(Order::getCreatedAt));
        Page<OrderVO> voPage = convertToVOPage(orderPage);
        prepareUserOrderList(voPage.getRecords());
        return voPage;
    }

    /** 只查询当前用户已取出的订单。改签原票、补差及跨单拆分退款均按实际流水计一次。 */
    private void prepareUserOrderList(List<OrderVO> records) {
        if (records.isEmpty()) {
            return;
        }
        List<Long> ids = records.stream().map(OrderVO::getId).toList();
        Map<Long, BigDecimal> net = new HashMap<>();
        List<PaymentRecord> payments = paymentRecordMapper.selectList(
                new LambdaQueryWrapper<PaymentRecord>()
                        .select(PaymentRecord::getOrderId, PaymentRecord::getAmount, PaymentRecord::getOutTradeNo)
                        .in(PaymentRecord::getOrderId, ids)
                        .eq(PaymentRecord::getStatus, "SUCCESS"));
        for (PaymentRecord p : payments) {
            if (p.getAmount() == null) {
                continue;
            }
            boolean refund = p.getOutTradeNo() != null && p.getOutTradeNo().startsWith("REFUND_");
            net.merge(p.getOrderId(), refund ? p.getAmount().negate() : p.getAmount(), BigDecimal::add);
        }
        List<Long> reviewing = records.stream().filter(v -> "REFUND_PENDING".equals(v.getStatus()))
                .map(OrderVO::getId).toList();
        Map<Long, BigDecimal> pending = new HashMap<>();
        if (!reviewing.isEmpty()) {
            for (ChangeRefund request : changeRefundMapper.selectList(new LambdaQueryWrapper<ChangeRefund>()
                    .select(ChangeRefund::getOrderId, ChangeRefund::getRefundAmount)
                    .in(ChangeRefund::getOrderId, reviewing)
                    .eq(ChangeRefund::getType, "REFUND").eq(ChangeRefund::getStatus, "PENDING"))) {
                if (request.getRefundAmount() != null) {
                    pending.merge(request.getOrderId(), request.getRefundAmount(), BigDecimal::add);
                }
            }
        }
        for (OrderVO v : records) {
            v.setAdminRemark(null);
            // 历史订单可能早于流水表。只在缺少流水时使用订单上已经支付的金额。
            boolean legacyPaid = "PAID".equals(v.getStatus()) || "CHANGED".equals(v.getStatus())
                    || "REFUND_PENDING".equals(v.getStatus());
            BigDecimal fallback = legacyPaid && v.getPrice() != null ? v.getPrice() : BigDecimal.ZERO;
            v.setNetPaidAmount(net.getOrDefault(v.getId(), fallback));
            v.setPendingRefundAmount(pending.getOrDefault(v.getId(), BigDecimal.ZERO));
        }
    }

    /**
     * Get a single order by ID (admin use, no ownership check).
     */
    public OrderVO getOrderById(Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            return null;
        }
        return toOrderVO(order);
    }

    /**
     * Get a single order by ID with ownership verification (user-facing).
     */
    public OrderVO getOrderById(Long id, Long userId) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            throw new com.flight.exception.ResourceNotFoundException("订单");
        }
        if (!order.getUserId().equals(userId)) {
            throw new com.flight.exception.ForbiddenException("无权访问此订单");
        }
        OrderVO vo = toOrderVO(order);
        // 用户端出口剥离管理员内部备注，避免通过订单详情泄露
        if (vo != null) {
            vo.setAdminRemark(null);
        }
        return vo;
    }

    /**
     * Get all orders (admin).
     */
    public List<OrderVO> getAllOrders() {
        List<Order> orders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>().orderByDesc(Order::getCreatedAt));
        return toOrderVOList(orders);
    }

    /**
     * Get a paginated list of all orders (admin), ordered by creation time descending.
     *
     * @param page 1-based page number
     * @param size page size
     * @return a Page of OrderVOs with records, total, current page and size populated
     */
    public Page<OrderVO> getAllOrders(int page, int size) {
        return getAllOrders(page, size, null, null, null, null, null);
    }

    /**
     * Get a paginated list of orders for the admin console with optional filters.
     *
     * @param page      1-based page number
     * @param size      page size
     * @param orderNo   order number fuzzy filter
     * @param keyword   user email or phone fuzzy filter
     * @param status    order status (must map to {@link OrderStatusEnum})
     * @param startDate inclusive creation date lower bound
     * @param endDate   inclusive creation date upper bound
     * @return a Page of OrderVOs with records and total populated
     */
    public Page<OrderVO> getAllOrders(int page, int size,
                                      String orderNo, String keyword, String status,
                                      LocalDate startDate, LocalDate endDate) {
        return getAllOrders(page, size, OrderSearchCondition.builder()
                .orderNo(orderNo)
                .keyword(keyword)
                .status(status)
                .startDate(startDate)
                .endDate(endDate)
                .build());
    }

    /**
     * Get a paginated list of orders for the admin console with extended filters.
     *
     * @param page      1-based page number
     * @param size      page size
     * @param condition extended filter condition; never {@code null}
     * @return a Page of OrderVOs with records and total populated
     */
    public Page<OrderVO> getAllOrders(int page, int size, OrderSearchCondition condition) {
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .like(condition.getOrderNo() != null && !condition.getOrderNo().isBlank(),
                        Order::getOrderNo, condition.getOrderNo())
                .orderByDesc(Order::getCreatedAt);
        if (!applyOrderFilters(wrapper, condition)) {
            return emptyOrderPage(page, size);
        }
        Page<Order> orderPage = orderMapper.selectPage(new Page<>(page, size), wrapper);
        return convertToVOPage(orderPage);
    }

    /**
     * 把扩展过滤条件追加到查询包装器上。
     *
     * @param wrapper   订单查询包装器
     * @param condition 过滤条件
     * @return {@code false} 表示某个前置条件（航司 / 航班 / 城市 / 支付渠道）没有任何匹配记录，
     *         调用方应直接返回空页，无需再查数据库
     */
    private boolean applyOrderFilters(LambdaQueryWrapper<Order> wrapper, OrderSearchCondition condition) {
        String status = condition.getStatus();
        if (status != null && !status.isBlank()) {
            OrderStatusEnum statusEnum = OrderStatusEnum.fromString(status);
            if (statusEnum == null) {
                throw new BadRequestException("无效的订单状态: " + status);
            }
            wrapper.eq(Order::getStatus, statusEnum.name());
        }

        LocalDate startDate = condition.getStartDate();
        if (startDate != null) {
            wrapper.ge(Order::getCreatedAt, startDate.atStartOfDay());
        }
        LocalDate endDate = condition.getEndDate();
        if (endDate != null) {
            wrapper.lt(Order::getCreatedAt, endDate.plusDays(1).atStartOfDay());
        }

        BigDecimal minAmount = condition.getMinAmount();
        if (minAmount != null) {
            // V71：金额筛选口径是「本单实付」，数据源改为 paid_amount（price 已废弃）
            wrapper.ge(Order::getPaidAmount, minAmount);
        }
        BigDecimal maxAmount = condition.getMaxAmount();
        if (maxAmount != null) {
            wrapper.le(Order::getPaidAmount, maxAmount);
        }

        String keyword = condition.getKeyword();
        if (keyword != null && !keyword.isBlank()) {
            applyKeywordFilter(wrapper, keyword);
        }

        String airline = condition.getAirline();
        if (airline != null && !airline.isBlank()) {
            List<Long> flightIds = findFlightIdsByAirline(airline);
            if (flightIds.isEmpty()) {
                return false;
            }
            wrapper.in(Order::getFlightId, flightIds);
        }

        String flightNo = condition.getFlightNo();
        if (flightNo != null && !flightNo.isBlank()) {
            List<Long> flightIds = findFlightIdsByFlightNo(flightNo);
            if (flightIds.isEmpty()) {
                return false;
            }
            wrapper.in(Order::getFlightId, flightIds);
        }

        String depCity = condition.getDepCity();
        if (depCity != null && !depCity.isBlank()) {
            List<Long> flightIds = findFlightIdsByCity(depCity, true);
            if (flightIds.isEmpty()) {
                return false;
            }
            wrapper.in(Order::getFlightId, flightIds);
        }

        String arrCity = condition.getArrCity();
        if (arrCity != null && !arrCity.isBlank()) {
            List<Long> flightIds = findFlightIdsByCity(arrCity, false);
            if (flightIds.isEmpty()) {
                return false;
            }
            wrapper.in(Order::getFlightId, flightIds);
        }

        String paymentChannel = condition.getPaymentChannel();
        if (paymentChannel != null && !paymentChannel.isBlank()) {
            List<Long> orderIds = findOrderIdsByPaymentChannel(paymentChannel);
            if (orderIds.isEmpty()) {
                return false;
            }
            wrapper.in(Order::getId, orderIds);
        }

        Boolean couponUsed = condition.getCouponUsed();
        if (couponUsed != null) {
            if (couponUsed) {
                wrapper.isNotNull(Order::getCouponId);
            } else {
                wrapper.isNull(Order::getCouponId);
            }
        }

        String contactKeyword = condition.getContactKeyword();
        if (contactKeyword != null && !contactKeyword.isBlank()) {
            String ck = contactKeyword.trim();
            wrapper.and(w -> w.like(Order::getContactName, ck)
                    .or().like(Order::getContactPhone, ck));
        }
        return true;
    }

    /**
     * 多字段关键字匹配：订单号 LIKE / 命中用户（邮箱、手机号）/ 命中航班号。
     */
    private void applyKeywordFilter(LambdaQueryWrapper<Order> wrapper, String keyword) {
        String kw = keyword.trim();
        // Multi-field LIKE: order_no / user.email / user.phone / flight.flight_no.
        // email/phone are PII-encrypted at rest; LIKE on ciphertext is best-effort,
        // plaintext fields (order_no, flight_no) provide the primary match path.
        final List<Long> matchedUserIds = userMapper.selectList(
                        new LambdaQueryWrapper<User>()
                                .like(User::getEmail, kw)
                                .or()
                                .like(User::getPhone, kw))
                .stream()
                .map(User::getId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        final List<Long> matchedFlightIdsByKw = flightMapper.selectList(
                        new LambdaQueryWrapper<Flight>()
                                .like(Flight::getFlightNo, kw))
                .stream()
                .map(Flight::getId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        wrapper.and(w -> {
            w.like(Order::getOrderNo, kw);
            if (!matchedUserIds.isEmpty()) {
                w.or().in(Order::getUserId, matchedUserIds);
            }
            if (!matchedFlightIdsByKw.isEmpty()) {
                w.or().in(Order::getFlightId, matchedFlightIdsByKw);
            }
        });
    }

    /** 解析航司代码对应的航班 ID；航司不存在时返回空列表。 */
    private List<Long> findFlightIdsByAirline(String airline) {
        Airline matchedAirline = airlineMapper.selectOne(
                new LambdaQueryWrapper<Airline>()
                        .eq(Airline::getCode, airline.trim().toUpperCase(Locale.ROOT)));
        if (matchedAirline == null) {
            return Collections.emptyList();
        }
        return flightMapper.selectList(
                        new LambdaQueryWrapper<Flight>()
                                .eq(Flight::getAirlineId, matchedAirline.getId()))
                .stream()
                .map(Flight::getId)
                .filter(id -> id != null)
                .distinct()
                .toList();
    }

    /** 解析航班号模糊匹配对应的航班 ID。 */
    private List<Long> findFlightIdsByFlightNo(String flightNo) {
        return flightMapper.selectList(
                        new LambdaQueryWrapper<Flight>()
                                .like(Flight::getFlightNo, flightNo.trim()))
                .stream()
                .map(Flight::getId)
                .filter(id -> id != null)
                .distinct()
                .toList();
    }

    /**
     * 解析城市对应的航班 ID。
     *
     * @param departure {@code true} 按出发机场匹配，{@code false} 按到达机场匹配
     */
    private List<Long> findFlightIdsByCity(String city, boolean departure) {
        List<Long> airportIds = airportMapper.selectList(
                        new LambdaQueryWrapper<Airport>()
                                .eq(Airport::getCity, city.trim()))
                .stream()
                .map(Airport::getId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        if (airportIds.isEmpty()) {
            return Collections.emptyList();
        }
        LambdaQueryWrapper<Flight> flightQuery = new LambdaQueryWrapper<>();
        if (departure) {
            flightQuery.in(Flight::getDepartureAirportId, airportIds);
        } else {
            flightQuery.in(Flight::getArrivalAirportId, airportIds);
        }
        return flightMapper.selectList(flightQuery).stream()
                .map(Flight::getId)
                .filter(id -> id != null)
                .distinct()
                .toList();
    }

    /** 解析支付渠道对应的订单 ID。 */
    private List<Long> findOrderIdsByPaymentChannel(String paymentChannel) {
        return paymentRecordMapper.selectList(
                        new LambdaQueryWrapper<PaymentRecord>()
                                .eq(PaymentRecord::getChannel, paymentChannel.trim()))
                .stream()
                .map(PaymentRecord::getOrderId)
                .filter(id -> id != null)
                .distinct()
                .toList();
    }

    /** 构造记录与总数均为空的订单分页结果。 */
    private Page<OrderVO> emptyOrderPage(int page, int size) {
        Page<OrderVO> emptyPage = new Page<>(page, size);
        emptyPage.setTotal(0);
        emptyPage.setRecords(Collections.emptyList());
        return emptyPage;
    }

    /**
     * Get full order detail for admin, including buyer information, payment records
     * and change/refund records.
     *
     * @param id order id
     * @return the order detail
     * @throws ResourceNotFoundException if the order does not exist
     */
    public OrderDetailVO getOrderDetail(Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            throw new ResourceNotFoundException("订单");
        }
        return buildOrderDetailVO(order);
    }

    /**
     * Build a full {@link OrderDetailVO} from an order entity.
     */
    private OrderDetailVO buildOrderDetailVO(Order order) {
        OrderVO base = toOrderVO(order);
        OrderDetailVO detail = new OrderDetailVO();
        if (base != null) {
            BeanUtils.copyProperties(base, detail);
        }

        if (order.getUserId() != null) {
            User user = userMapper.selectById(order.getUserId());
            if (user != null) {
                detail.setBuyerUsername(user.getUsername());
                detail.setBuyerEmail(piiCryptoService.decrypt(user.getEmail()));
                detail.setBuyerPhone(piiCryptoService.decrypt(user.getPhone()));
            }
        }

        List<PaymentRecord> payments = paymentRecordMapper.selectList(
                new LambdaQueryWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getOrderId, order.getId())
                        .orderByDesc(PaymentRecord::getCreatedAt));
        detail.setPayments(payments.stream().map(this::toPaymentRecordVO).toList());

        List<ChangeRefund> records = changeRefundMapper.selectList(
                new LambdaQueryWrapper<ChangeRefund>()
                        .eq(ChangeRefund::getOrderId, order.getId())
                        .orderByDesc(ChangeRefund::getCreatedAt));
        detail.setChangeRefunds(records.stream().map(this::toChangeRefundVO).toList());

        return detail;
    }

    private PaymentRecordVO toPaymentRecordVO(PaymentRecord record) {
        PaymentRecordVO vo = new PaymentRecordVO();
        BeanUtils.copyProperties(record, vo);
        return vo;
    }

    private ChangeRefundVO toChangeRefundVO(ChangeRefund record) {
        ChangeRefundVO vo = new ChangeRefundVO();
        BeanUtils.copyProperties(record, vo);
        return vo;
    }

    /**
     * Get all orders that share the same groupOrderNo.
     * Used by the payment page to display all passengers in a group booking.
     */
    public List<OrderVO> getOrdersByGroupNo(String groupOrderNo) {
        List<Order> orders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getGroupOrderNo, groupOrderNo)
                        .orderByAsc(Order::getCreatedAt));
        List<OrderVO> vos = toOrderVOList(orders);
        // 组内首单（创建最早）填充 passengerCount，便于前端展示本组人数
        if (!vos.isEmpty()) {
            vos.get(0).setPassengerCount(vos.size());
        }
        // 用户端（支付页）出口剥离管理员内部备注
        vos.forEach(v -> v.setAdminRemark(null));
        return vos;
    }

    /**
     * Refund an order: calculate fee, release seat, update status.
     */
    /**
     * User-initiated refund request.
     * The order transitions to {@code REFUND_PENDING} and awaits admin audit
     * instead of being refunded directly.  Seat release, inventory restore,
     * mileage deduction, and payment gateway refund all happen during admin audit.
     */
    @Transactional
    public OrderVO refundOrder(Long orderId, Long userId, String reason) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new ResourceNotFoundException("订单");
        }
        if (!order.getUserId().equals(userId)) {
            throw new ForbiddenException("无权操作此订单");
        }

        OrderVO existing = checkRefundIdempotency(order, false);
        if (existing != null) {
            return existing;
        }

        // SubTask 9.2: Allow retry when order is REFUND_PENDING due to CHANNEL_FAILED.
        // The early PAID check below would otherwise reject the retry before the
        // CHANNEL_FAILED retry logic inside withRefundLock can run.
        boolean isChannelFailedRetry = "REFUND_PENDING".equals(order.getStatus())
                && findChannelFailedRefundRecord(orderId) != null;

        if (!"PAID".equals(order.getStatus()) && !isChannelFailedRetry) {
            throw new BadRequestException("只有已支付的订单才能退票");
        }

        Flight flight = flightMapper.selectById(order.getFlightId());
        if (flight == null) {
            throw new ResourceNotFoundException("航班");
        }

        return withRefundLock(orderId, userId, () -> {
            Order freshOrder = orderMapper.selectById(orderId);
            OrderVO innerExisting = checkRefundIdempotency(freshOrder, false);
            if (innerExisting != null) {
                return innerExisting;
            }
            // 退款基数：普通订单 = 实付价；改签新订单 = 新票票面价（见 resolveTicketValue）
            BigDecimal refundBase = resolveTicketValue(freshOrder);

            // SubTask 9.2: 检测 CHANNEL_FAILED 重试场景
            // 当订单处于 REFUND_PENDING 且最新 REFUND 记录为 CHANNEL_FAILED 时，
            // 允许用户重试：更新现有记录回 PENDING，不创建新记录（避免违反唯一约束）
            ChangeRefund failedRecord = findChannelFailedRefundRecord(orderId);
            if (failedRecord != null) {
                if (!"REFUND_PENDING".equals(freshOrder.getStatus())) {
                    // 状态不一致，记录日志并按正常流程处理
                    log.warn("CHANNEL_FAILED 重试但订单状态非 REFUND_PENDING: orderId={}, status={}",
                            orderId, freshOrder.getStatus());
                } else {
                    log.info("CHANNEL_FAILED 退款重试: orderId={}, changeRefundId={} 重置为 PENDING",
                            orderId, failedRecord.getId());

                    failedRecord.setOriginalAmount(refundBase);
                    BigDecimal retryFee;
                    User retryUser = memberService.getMemberInfo(userId);
                    if (retryUser != null && "PLATINUM".equals(retryUser.getMemberLevel())) {
                        retryFee = BigDecimal.ZERO;
                    } else {
                        retryFee = calculateRefundFee(refundBase, flight.getDepartureTime());
                    }
                    BigDecimal retryRefundAmount = refundBase.subtract(retryFee);
                    failedRecord.setFee(retryFee);
                    failedRecord.setRefundAmount(retryRefundAmount);
                    failedRecord.setReason(HtmlEscapeUtil.escapeHtml(reason));
                    failedRecord.setStatus("PENDING");
                    failedRecord.setCreatedAt(LocalDateTime.now());
                    changeRefundMapper.updateById(failedRecord);

                    logAudit("REFUND_RETRY_REQUESTED", "ORDER", orderId,
                            "用户重试退款（上次渠道失败），预估手续费 " + retryFee.toPlainString()
                                    + "，预估退款 " + retryRefundAmount.toPlainString()
                                    + "，原因: " + (reason != null ? reason : "未填写"),
                            "CHANNEL_FAILED", "PENDING", "SUCCESS");

                    return toOrderVO(freshOrder);
                }
            }

            if (!"PAID".equals(freshOrder.getStatus())) {
                throw new BadRequestException("只有已支付的订单才能退票");
            }

            // Calculate estimated refund fee for admin reference
            User refundUser = memberService.getMemberInfo(userId);
            BigDecimal fee;
            if (refundUser != null && "PLATINUM".equals(refundUser.getMemberLevel())) {
                fee = BigDecimal.ZERO;
            } else {
                fee = calculateRefundFee(refundBase, flight.getDepartureTime());
            }
            BigDecimal refundAmount = refundBase.subtract(fee);

            // Transition to REFUND_PENDING (NOT REFUNDED) — admin audit required
            String newStatus = orderStateMachine.transition(freshOrder.getStatus(), OrderEvent.REQUEST_REFUND);
            Integer oldVersion = freshOrder.getVersion();
            int rows = orderMapper.update(null,
                    new UpdateWrapper<Order>()
                            .eq("id", orderId)
                            .eq("version", oldVersion)
                            .set("status", newStatus)
                            .set("version", oldVersion + 1));
            if (rows == 0) {
                throw new OptimisticLockException("订单已被其他操作修改，无法申请退款");
            }
            freshOrder.setStatus(newStatus);
            freshOrder.setVersion(oldVersion + 1);

            // Create pending change_refund record for admin audit
            ChangeRefund record = new ChangeRefund();
            record.setOrderId(orderId);
            record.setType("REFUND");
            record.setOriginalAmount(refundBase);
            record.setFee(fee);
            record.setRefundAmount(refundAmount);
            record.setReason(HtmlEscapeUtil.escapeHtml(reason));
            record.setStatus("PENDING");
            record.setCreatedAt(LocalDateTime.now());
            changeRefundMapper.insert(record);

            logAudit("REFUND_REQUESTED", "ORDER", orderId,
                    "用户申请退票，预估手续费 " + fee.toPlainString()
                            + "，预估退款 " + refundAmount.toPlainString()
                            + "，原因: " + (reason != null ? reason : "未填写"),
                    "PAID", "REFUND_PENDING", "SUCCESS");

            return toOrderVO(freshOrder);
        });
    }

    /**
     * Admin audit of a refund request.
     * Only orders in {@code REFUND_PENDING} status can be audited.
     * <p>
     * approved=true: calls the payment channel refund API; only if the channel
     * refund succeeds does the order transition to {@code REFUNDED}, release the
     * seat, restore inventory, and deduct miles. If the channel refund fails,
     * the order stays {@code REFUND_PENDING} and the failure reason is recorded.
     * approved=false: reject the refund, update status to {@code REFUND_REJECTED}
     * and record the rejection reason.
     * <p>
     * Terminal states (REFUNDED / REFUND_REJECTED) cannot be re-audited —
     * throws IllegalStateException (mapped to HTTP 409).
     */
    @Transactional
    public OrderVO auditRefund(Long orderId, boolean approved, String remark) {
        String escapedRemark = HtmlEscapeUtil.escapeHtml(remark);
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new ResourceNotFoundException("订单");
        }

        // Terminal state check — REFUNDED/REFUND_REJECTED cannot be re-audited
        if ("REFUNDED".equals(order.getStatus()) || "REFUND_REJECTED".equals(order.getStatus())) {
            throw new IllegalStateException("订单已处于终态(" + order.getStatus() + ")，不可再次审核");
        }

        OrderVO existing = checkRefundIdempotency(order, true);
        if (existing != null) {
            return existing;
        }

        if (!"REFUND_PENDING".equals(order.getStatus())) {
            throw new BadRequestException("只有退款待审核的订单才能进行审核，当前状态: " + order.getStatus());
        }

        Flight flight = flightMapper.selectById(order.getFlightId());
        if (flight == null) {
            throw new ResourceNotFoundException("航班");
        }

        Long userId = order.getUserId();

        return withRefundLock(orderId, userId, () -> {
            // Re-check idempotency inside the lock using fresh order data
            Order freshOrder = orderMapper.selectById(orderId);

            // Terminal state check inside the lock as well
            if ("REFUNDED".equals(freshOrder.getStatus()) || "REFUND_REJECTED".equals(freshOrder.getStatus())) {
                throw new IllegalStateException("订单已处于终态(" + freshOrder.getStatus() + ")，不可再次审核");
            }

            OrderVO innerExisting = checkRefundIdempotency(freshOrder, true);
            if (innerExisting != null) {
                return innerExisting;
            }

            if (!"REFUND_PENDING".equals(freshOrder.getStatus())) {
                throw new BadRequestException("只有退款待审核的订单才能进行审核，当前状态: " + freshOrder.getStatus());
            }

            if (approved) {
                OrderVO channelFailure = handleApprovedRefund(freshOrder, flight, userId, orderId, escapedRemark);
                if (channelFailure != null) {
                    return channelFailure;
                }
            } else {
                rejectRefund(freshOrder, orderId, escapedRemark);
            }
            return toOrderVO(freshOrder);
        });
    }

    /**
     * 审核通过分支：计算退款金额、落库审批结果、调用渠道退款，成功后完成退票收尾。
     *
     * @return 渠道失败时直接返回给调用方的响应（订单保持 REFUND_PENDING）；成功时返回 {@code null}
     */
    private OrderVO handleApprovedRefund(Order freshOrder, Flight flight, Long userId,
                                         Long orderId, String escapedRemark) {
        // 退款基数：普通订单 = 实付价；改签新订单 = 新票票面价（见 resolveTicketValue）
        BigDecimal refundBase = resolveTicketValue(freshOrder);
        // Calculate refund fee (PLATINUM members get free refund)
        User refundUser = memberService.getMemberInfo(userId);
        BigDecimal fee;
        if (refundUser != null && "PLATINUM".equals(refundUser.getMemberLevel())) {
            fee = BigDecimal.ZERO;
        } else {
            fee = calculateRefundFee(refundBase, flight.getDepartureTime());
        }
        BigDecimal refundAmount = refundBase.subtract(fee);

        markPendingRefundApproved(orderId, freshOrder, fee, refundAmount, escapedRemark);

        // Call the payment channel refund API
        PaymentVO refundResult;
        try {
            // Pass the approved amount explicitly: processRefund runs in its own
            // REQUIRES_NEW transaction and would otherwise read the stale
            // request-time estimate rather than the figure just approved here.
            refundResult = paymentService.processRefund(orderId, userId, refundAmount);
        } catch (Exception channelEx) {
            // Channel call threw an exception — treat as channel failure
            log.warn("Refund channel call threw exception for orderId={}: {}", orderId, channelEx.getMessage());
            updateChangeRefundToChannelFailed(orderId, channelEx.getMessage());
            logAudit("REFUND_CHANNEL_FAILED", "ORDER", orderId,
                    "退款渠道调用异常: " + channelEx.getMessage(), null,
                    refundAmount.toPlainString(), "FAILED");
            // Order stays REFUND_PENDING
            return toOrderVO(freshOrder);
        }

        if (refundResult == null || !refundResult.isSuccess()) {
            // Channel refund failed — keep order as REFUND_PENDING, record failReason
            String failReason = refundResult != null && refundResult.getMessage() != null
                    ? refundResult.getMessage() : "退款渠道返回失败";
            updateChangeRefundToChannelFailed(orderId, failReason);
            logAudit("REFUND_CHANNEL_FAILED", "ORDER", orderId,
                    "退款渠道失败: " + failReason, null,
                    refundAmount.toPlainString(), "FAILED");
            // Order stays REFUND_PENDING
            return toOrderVO(freshOrder);
        }

        finalizeRefundedOrder(freshOrder, flight, userId, orderId);
        return null;
    }

    /**
     * 把 refundOrder 创建的 PENDING 退款记录更新为 APPROVED。
     *
     * <p>此处必须 UPDATE 而不能 INSERT：uk_change_refund_order_type (order_id, type)
     * 唯一约束不允许同一订单存在第二条 REFUND 记录。</p>
     *
     * <p>注意：该 UPDATE 对 processRefund() 不可见——它以 REQUIRES_NEW 运行，读不到本事务
     * 尚未提交的行，因此审批金额通过参数显式传入。</p>
     */
    private void markPendingRefundApproved(Long orderId, Order freshOrder, BigDecimal fee,
                                           BigDecimal refundAmount, String escapedRemark) {
        ChangeRefund pending = findPendingRefundRecord(orderId);
        if (pending == null) {
            throw new IllegalStateException(
                    "退款审核失败：订单 " + orderId + " 不存在 PENDING 状态的退款记录，可能数据已被外部修改");
        }
        pending.setOriginalAmount(resolveTicketValue(freshOrder));
        pending.setFee(fee);
        pending.setRefundAmount(refundAmount);
        pending.setReason(escapedRemark);
        pending.setStatus("APPROVED");
        pending.setCreatedAt(LocalDateTime.now());
        changeRefundMapper.updateById(pending);
    }

    /** 审核拒绝分支：状态流转为 REFUND_REJECTED，并把 PENDING 退款记录更新为 REJECTED。 */
    private void rejectRefund(Order freshOrder, Long orderId, String escapedRemark) {
        String newStatus = orderStateMachine.transition(freshOrder.getStatus(), OrderEvent.REJECT_REFUND);
        Integer oldVersion = freshOrder.getVersion();
        int rows = orderMapper.update(null,
                new UpdateWrapper<Order>()
                        .eq("id", orderId)
                        .eq("version", oldVersion)
                        .set("status", newStatus)
                        .set("version", oldVersion + 1));
        if (rows == 0) {
            throw new OptimisticLockException("订单已被其他操作修改，无法审核退款");
        }
        freshOrder.setStatus(newStatus);
        freshOrder.setVersion(oldVersion + 1);

        // UPDATE the existing PENDING change_refund record (created by
        // refundOrder) to REJECTED status. We MUST NOT INSERT a new record
        // because of the uk_change_refund_order_type (order_id, type) unique
        // constraint — same rationale as the approved branch above.
        ChangeRefund pendingReject = findPendingRefundRecord(orderId);
        if (pendingReject == null) {
            throw new IllegalStateException(
                    "退款审核失败：订单 " + orderId + " 不存在 PENDING 状态的退款记录，可能数据已被外部修改");
        }
        pendingReject.setOriginalAmount(resolveTicketValue(freshOrder));
        pendingReject.setFee(BigDecimal.ZERO);
        pendingReject.setRefundAmount(BigDecimal.ZERO);
        pendingReject.setReason(escapedRemark);
        pendingReject.setStatus("REJECTED");
        pendingReject.setCreatedAt(LocalDateTime.now());
        changeRefundMapper.updateById(pendingReject);
    }

    /** 渠道退款成功后的收尾：释放座位与库存、回滚里程、流转状态、发事件与 Outbox。 */
    private void finalizeRefundedOrder(Order freshOrder, Flight flight, Long userId, Long orderId) {
        // Release seat (notifyNext is handled by RefundCompletedEvent listener)
        Seat seat = seatMapper.selectById(freshOrder.getSeatId());
        if (seat != null) {
            seatService.releaseSeat(freshOrder.getSeatId());
        }

        // Restore deducted inventory segment
        if (freshOrder.getSegmentId() != null) {
            inventoryService.restore(freshOrder.getSegmentId());
        }

        // 释放优惠券
        if (freshOrder.getCouponId() != null) {
            couponService.releaseCoupon(freshOrder.getUserId(), freshOrder.getCouponId(), orderId);
        }

        // Update order status to REFUNDED with optimistic lock
        String newStatus = orderStateMachine.transition(freshOrder.getStatus(), OrderEvent.REFUND);
        Integer oldVersion = freshOrder.getVersion();
        LocalDateTime now = LocalDateTime.now();
        int rows = orderMapper.update(null,
                new UpdateWrapper<Order>()
                        .eq("id", orderId)
                        .eq("version", oldVersion)
                        .set("status", newStatus)
                        .set("refunded_at", now)
                        .set("version", oldVersion + 1));
        if (rows == 0) {
            throw new OptimisticLockException("订单已被其他操作修改，无法审核退款");
        }
        freshOrder.setStatus(newStatus);
        freshOrder.setRefundedAt(now);
        freshOrder.setVersion(oldVersion + 1);

        // Rollback miles issued when the order was paid (with compensation).
        // 用退款基数而非 price：改签新订单 price 可能为 0，用它回滚里程等于完全不扣，
        // 用户退掉整张票却保留全部里程。改签订单的基数取新票票面价（见 resolveTicketValue）。
        BigDecimal milesBase = resolveTicketValue(freshOrder);
        try {
            memberService.deductMiles(userId, milesBase, freshOrder.getOrderNo());
            logAudit("REFUND_MILES_DEDUCTED", "ORDER", orderId,
                    "退款里程扣减成功", null,
                    milesBase.toPlainString(), "SUCCESS");
        } catch (Exception milesEx) {
            log.warn("Miles deduction failed for orderId={}, userId={}: {} — compensation record created",
                    orderId, userId, milesEx.getMessage());
            MilesCompensationRecord compensation = new MilesCompensationRecord();
            compensation.setOrderId(orderId);
            compensation.setUserId(userId);
            compensation.setMiles(milesBase);
            compensation.setStatus("PENDING");
            compensation.setRetryCount(0);
            String errMsg = milesEx.getMessage();
            if (errMsg != null && errMsg.length() > 1000) {
                errMsg = errMsg.substring(0, 1000);
            }
            compensation.setErrorMsg(errMsg);
            compensation.setCreatedAt(LocalDateTime.now());
            compensation.setUpdatedAt(LocalDateTime.now());
            milesCompensationRecordMapper.insert(compensation);
            logAudit("MILES_DEDUCT_FAILED", "ORDER", orderId,
                    "退款里程扣减失败，已写入补偿记录", null,
                    milesBase.toPlainString(), "FAILED");
        }

        eventPublisher.publishEvent(new RefundCompletedEvent(userId, toOrderVO(freshOrder), flight.getId()));

        // 写入 Outbox：WAITLIST_NOTIFY 类型，与退票事务原子提交，
        // 由 OutboxPublisher 异步投递到 waitlist.notify.queue
        outboxPublisher.saveToOutbox(
                "waitlist.notify",
                flight.getId(),
                Map.of("flightId", flight.getId()));

        // 事务提交后清除搜索缓存（释放座位 + 回补库存后余票变化）
        // 并触发候补通知：afterCommit 确保事务已提交，notifyNext 能查到已释放的 AVAILABLE 座位。
        // 修复 reserve-seat-for-waitlist 引入的 @Async 事件时序问题：
        // RefundCompletedEvent 的 @Async listener 在事务提交前执行 notifyNext 会查不到座位。
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                cacheService.evictFlightRelatedCache(freshOrder.getFlightId());
                try {
                    waitingService.notifyNext(freshOrder.getFlightId());
                } catch (Exception e) {
                    log.warn("Failed to notify waiting queue after refund audit (orderId={}): {}",
                            orderId, e.getMessage());
                }
            }
        });
    }

    /**
     * Update the most recent REFUND ChangeRefund record to CHANNEL_FAILED status
     * with the given failure reason.
     */
    private void updateChangeRefundToChannelFailed(Long orderId, String failReason) {
        ChangeRefund latest = changeRefundMapper.selectOne(
                new LambdaQueryWrapper<ChangeRefund>()
                        .eq(ChangeRefund::getOrderId, orderId)
                        .eq(ChangeRefund::getType, "REFUND")
                        .orderByDesc(ChangeRefund::getCreatedAt)
                        .last("LIMIT 1"));
        if (latest != null) {
            String reason = failReason;
            if (reason != null && reason.length() > MAX_CHANGE_REASON_LENGTH) {
                reason = reason.substring(0, MAX_CHANGE_REASON_LENGTH);
            }
            latest.setStatus("CHANNEL_FAILED");
            latest.setReason(HtmlEscapeUtil.escapeHtml(reason));
            changeRefundMapper.updateById(latest);
        }
    }

    /**
     * Update the reason of the most recent REFUND ChangeRefund record.
     * Called after PaymentService.processRefund succeeds so the user's
     * refund reason is preserved instead of the default gateway reason.
     */
    @Transactional
    public void updateRefundReason(Long orderId, String reason) {
        ChangeRefund record = changeRefundMapper.selectOne(
                new LambdaQueryWrapper<ChangeRefund>()
                        .eq(ChangeRefund::getOrderId, orderId)
                        .eq(ChangeRefund::getType, "REFUND")
                        .orderByDesc(ChangeRefund::getCreatedAt)
                        .last("LIMIT 1"));
        if (record != null) {
            record.setReason(HtmlEscapeUtil.escapeHtml(reason));
            changeRefundMapper.updateById(record);
        }
    }

    /**
     * Preview the cost breakdown of a ticket change without actually performing it.
     * Returns the price difference, change fee, and payable/refundable amounts.
     */
    public ChangePreviewVO previewChange(Long orderId, Long newFlightId, Long newSeatId, Long userId) {
        // 1. 查询原订单，校验归属和状态（PAID）
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new ResourceNotFoundException("订单");
        }
        if (!order.getUserId().equals(userId)) {
            throw new ForbiddenException("无权操作此订单");
        }
        if (!"PAID".equals(order.getStatus())) {
            throw new BadRequestException("只有已支付的订单才能改签");
        }

        // 获取原航班（用于计算改签费）
        Flight oldFlight = flightMapper.selectById(order.getFlightId());
        if (oldFlight == null) {
            throw new ResourceNotFoundException("原航班");
        }

        // 2. 查询新座位，校验归属新航班且状态为 AVAILABLE
        Seat newSeat = seatMapper.selectById(newSeatId);
        if (newSeat == null) {
            throw new ResourceNotFoundException("新座位");
        }
        if (!newSeat.getFlightId().equals(newFlightId)) {
            throw new BadRequestException("座位不属于该航班");
        }
        if (newSeat.getStatus() == null || newSeat.getStatus() != Seat.STATUS_AVAILABLE) {
            throw new BadRequestException("新座位不可用");
        }

        // 2.5 新航班状态校验：拒绝已取消/已起飞（与执行路径 validateAndLockNewSeat 一致）
        Flight newFlight = flightMapper.selectById(newFlightId);
        if (newFlight == null) {
            throw new ResourceNotFoundException("新航班");
        }
        if ("CANCELLED".equals(newFlight.getStatus())) {
            throw new BadRequestException("新航班已取消，无法改签");
        }
        if (newFlight.getDepartureTime() != null && newFlight.getDepartureTime().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("新航班已起飞，无法改签");
        }

        // 3. 获取新座位价格
        BigDecimal newPrice = newSeat.getPrice();
        // D-17: 这里的 originalPrice 必须是「当前这张票的票面价值」，不能是本单实付金额。
        // 改签订单的 paid_amount 只承载「上次改签补的差价」，连续改签时拿它当基数会把已经付过的
        // 票款再算一遍（例：800→2240→4400 实付 5200，票面只值 4400，多收 800）。
        BigDecimal originalPrice = resolveTicketValue(order);

        // 4. 计算价差 = newPrice - originalPrice
        BigDecimal priceDiff = newPrice.subtract(originalPrice);

        // 5. 计算改签费（复用 calculateChangeFee 方法，同样按票面价值算）
        BigDecimal changeFee = calculateChangeFee(originalPrice, oldFlight.getDepartureTime());

        // 6. totalPayable = max(0, priceDiff + changeFee)
        BigDecimal totalPayable = priceDiff.add(changeFee).max(BigDecimal.ZERO);

        // 7. totalRefundable = max(0, -priceDiff - changeFee)
        BigDecimal totalRefundable = priceDiff.add(changeFee).negate().max(BigDecimal.ZERO);

        // 8. 构建 ChangePreviewVO 返回
        ChangePreviewVO vo = new ChangePreviewVO();
        vo.setOriginalPrice(originalPrice);
        vo.setNewPrice(newPrice);
        vo.setPriceDiff(priceDiff);
        vo.setChangeFee(changeFee);
        vo.setTotalPayable(totalPayable);
        vo.setTotalRefundable(totalRefundable);
        return vo;
    }

    /**
     * Change ticket to a new flight/seat.
     */
    @Transactional
    public OrderVO changeOrder(Long orderId, Long userId, Long newFlightId, Long newSeatId, String reason) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new ResourceNotFoundException("订单");
        }
        if (!order.getUserId().equals(userId)) {
            throw new ForbiddenException("无权操作此订单");
        }
        if (!"PAID".equals(order.getStatus())) {
            throw new BadRequestException("只有已支付的订单才能改签");
        }

        // Get old flight info
        Flight oldFlight = flightMapper.selectById(order.getFlightId());
        if (oldFlight == null) {
            throw new ResourceNotFoundException("原航班");
        }

        // 起飞后不允许改签
        if (oldFlight.getDepartureTime() != null
                && oldFlight.getDepartureTime().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("航班已起飞，无法改签");
        }

        // Calculate change fee
        // D-17: 改签费基数同样必须取票面价值，否则连续改签会按「上次补的差价」重复收费。
        BigDecimal changeFee = calculateChangeFee(resolveTicketValue(order), oldFlight.getDepartureTime());

        // Validate and lock new seat
        Seat newSeat = validateAndLockNewSeat(newFlightId, newSeatId);

        // Deduct inventory for the new flight/cabin (same flow as createOrder)
        CabinClass newCabin = cabinClassMapper.selectById(newSeat.getCabinClassId());
        if (newCabin == null) {
            throw new ResourceNotFoundException("舱位");
        }
        int redisInv = inventoryService.getRedisInventory(newFlightId, newCabin.getId());
        if (redisInv <= 0) {
            throw new BadRequestException("新航班库存不足");
        }
        Long segmentId = inventoryService.tryDeduct(newFlightId, newCabin.getId());
        if (segmentId == null) {
            throw new BadRequestException("新航班库存扣减失败");
        }

        // Release old seat
        Seat oldSeat = seatMapper.selectById(order.getSeatId());
        if (oldSeat != null) {
            seatService.releaseSeat(order.getSeatId());
            // Task 6.1: notifyNext 改为 afterCommit 回调，避免事务内调用导致 FOR UPDATE 锁持有至外层提交。
            // notifyNext 使用 REQUIRES_NEW 独立事务，须等座位释放写入提交后才能读到新释放的可用座位。
            final Long releasedFlightId = order.getFlightId();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    waitingService.notifyNext(releasedFlightId);
                }
            });
        }

        // Compute price difference and refundable amount
        // priceDiff: positive = new seat costs MORE (user pays extra), negative = new seat is CHEAPER (refund)
        // D-17: 基数取「当前票面价值」（resolveTicketValue），不能取本单实付金额——后者在
        // 连续改签时只是上一段差价，用它算会把已付票款重复收取。
        BigDecimal priceDiff = newSeat.getPrice().subtract(resolveTicketValue(order));
        // 本次改签的应付金额 = max(0, 价差 + 改签费)，与 ChangePreviewVO.totalPayable 完全一致
        BigDecimal amountDue = priceDiff.add(changeFee).max(BigDecimal.ZERO);
        BigDecimal totalRefundable = priceDiff.add(changeFee).negate().max(BigDecimal.ZERO);

        // Create new order
        String orderNo = UUID.randomUUID().toString().replace("-", "").substring(0, ORDER_NO_LENGTH).toUpperCase(Locale.ROOT);

        // New order status: PENDING when user needs to pay the difference, PAID otherwise
        boolean needPayDiff = amountDue.compareTo(BigDecimal.ZERO) > 0;

        Order newOrder = new Order();
        newOrder.setOrderNo(orderNo);
        newOrder.setUserId(userId);
        newOrder.setFlightId(newFlightId);
        newOrder.setSeatId(newSeatId);
        // Carry the deducted inventory segment onto the rebooked order. Both restore
        // paths -- cancelOrder (see "Restore deducted inventory segment") and the
        // refund flow -- call inventoryService.restore() ONLY when segmentId is
        // non-null. Omitting it here meant every rebooking permanently lost a segment:
        // the new flight's seats were deducted from DB and Redis but never returned,
        // so availability decayed until the flight showed a false sell-out.
        newOrder.setSegmentId(segmentId);
        newOrder.setPassengerName(order.getPassengerName());
        newOrder.setPassengerIdCard(order.getPassengerIdCard());
        newOrder.setPassengerPhone(order.getPassengerPhone());
        newOrder.setTicketType(order.getTicketType());
        // 新订单只承载「本次改签需实际支付」的金额（价差 + 改签费），而非整张新票的票价。
        // 原订单已支付的票价继续作为新票的已付部分；若此处写入整张新票价，
        // 用户会在保留原订单付款的同时被再收一次全额，等于为原票重复付费（改签溢价双重收费）。
        newOrder.setPaidAmount(amountDue);
        // 记录新票的真实票面价（新座位价格）。paid_amount 只表示本次改签应付金额，退票时若拿
        // 它当基数，改签到更便宜座位（amountDue=0）的新订单将退不回任何钱，而原订单
        // 已是 CHANGED 不可退，用户已付票款就此丢失（D-15）；连续改签时又会把上次差价
        // 当成票面价重复收费（D-17）。改签订单没有优惠，ticket_value 就是纯票面价。
        newOrder.setTicketValue(newSeat.getPrice());
        newOrder.setOriginalPrice(newSeat.getPrice());
        newOrder.setStatus(needPayDiff ? "PENDING" : "PAID");
        newOrder.setCreatedAt(LocalDateTime.now());
        if (!needPayDiff) {
            newOrder.setPaidAt(LocalDateTime.now());
        }
        orderMapper.insert(newOrder);

        // Mark old order as CHANGED with optimistic lock
        String changeStatus = orderStateMachine.transition(order.getStatus(), OrderEvent.CHANGE);
        Integer changeOldVersion = order.getVersion();
        int changeRows = orderMapper.update(null,
                new UpdateWrapper<Order>()
                        .eq("id", orderId)
                        .eq("version", changeOldVersion)
                        .set("status", changeStatus)
                        .set("version", changeOldVersion + 1));
        if (changeRows == 0) {
            throw new OptimisticLockException("订单已被其他操作修改，无法改签");
        }
        order.setStatus(changeStatus);
        order.setVersion(changeOldVersion + 1);

        // 审计日志：记录原订单与新订单的双向关联，便于追溯
        logAudit("CHANGE_ORDER", "ORDER", orderId,
                "改签订单: 原订单 " + order.getOrderNo() + " → 新订单 " + newOrder.getOrderNo()
                        + " (新订单ID: " + newOrder.getId() + ")",
                "PAID", changeStatus, "SUCCESS");

        // Record change_refund
        // D-17: original_amount 记录本次改签前那张票的票面价值，而不是该订单上次补的差价。
        ChangeRefund record = buildChangeRefundRecord(orderId, resolveTicketValue(order), changeFee, priceDiff,
                newOrder.getId(), reason);
        changeRefundMapper.insert(record);

        // 有退款时，调用支付服务实际退款（退款金额 = 原价 - 新价 - 改签费 = totalRefundable）
        // SubTask 9.3: 改为异步退款，避免同步调用支付渠道阻塞 HTTP 请求触发 Gateway 504 超时
        // 异步退款在事务提交后由 eventExecutor 线程池执行，失败不影响改签订单状态
        if (totalRefundable.compareTo(BigDecimal.ZERO) > 0) {
            final Long orderIdForAsync = orderId;
            final Long userIdForAsync = userId;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    paymentService.processRefundAsync(orderIdForAsync, userIdForAsync);
                }
            });
        }

        // 事务提交后清除搜索缓存：改签同时影响旧航班（释放座位/回补库存）与新航班（扣减库存）
        Long oldFlightId = order.getFlightId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                cacheService.evictFlightRelatedCache(oldFlightId);
                cacheService.evictFlightRelatedCache(newFlightId);
            }
        });
        return toOrderVO(newOrder);
    }

    /**
     * Build a ChangeRefund record for a ticket change.
     */
    private ChangeRefund buildChangeRefundRecord(Long orderId, BigDecimal originalAmount,
                                                 BigDecimal changeFee, BigDecimal priceDiff,
                                                 Long newOrderId, String reason) {
        ChangeRefund record = new ChangeRefund();
        record.setOrderId(orderId);
        record.setType("CHANGE");
        record.setOriginalAmount(originalAmount);
        record.setFee(changeFee);

        if (priceDiff.compareTo(BigDecimal.ZERO) > 0) {
            // New seat costs more: user owes priceDiff + changeFee, no refund
            record.setRefundAmount(BigDecimal.ZERO);
        } else {
            // New seat is cheaper or equal price: refund = |priceDiff| minus change fee
            BigDecimal refund = priceDiff.abs().subtract(changeFee);
            record.setRefundAmount(refund.compareTo(BigDecimal.ZERO) > 0 ? refund : BigDecimal.ZERO);
        }
        record.setNewOrderId(newOrderId);
        record.setReason(HtmlEscapeUtil.escapeHtml(reason));
        record.setStatus("APPROVED");
        record.setCreatedAt(LocalDateTime.now());
        return record;
    }

    /**
     * Validate that the new flight and seat exist, and lock the new seat.
     */
    private Seat validateAndLockNewSeat(Long newFlightId, Long newSeatId) {
        Flight newFlight = flightMapper.selectById(newFlightId);
        if (newFlight == null) {
            throw new ResourceNotFoundException("新航班");
        }

        // Validate new flight status: reject CANCELLED or already-departed flights
        // (mirrors createOrder guard; missing here let change/升级 bypass it)
        // fix-change-order-new-flight-status
        if ("CANCELLED".equals(newFlight.getStatus())) {
            throw new BadRequestException("新航班已取消，无法改签");
        }
        if (newFlight.getDepartureTime() != null && newFlight.getDepartureTime().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("新航班已起飞，无法改签");
        }

        Seat newSeat = seatMapper.selectById(newSeatId);
        if (newSeat == null) {
            throw new ResourceNotFoundException("新座位");
        }
        if (!newSeat.getFlightId().equals(newFlightId)) {
            throw new BadRequestException("座位不属于该航班");
        }
        if (newSeat.getStatus() == null || newSeat.getStatus() != Seat.STATUS_AVAILABLE) {
            throw new BadRequestException("新座位不可用");
        }

        int affected = seatService.lockSeat(newSeatId, "SOLD");
        if (affected == 0) {
            throw new BadRequestException("新座位已被抢购");
        }
        return newSeat;
    }

    /**
     * 解析「票面价值」——改签链上当前这张票值多少钱（退款基数 / 改签差价基数 / 里程回滚基数）。
     *
     * <p>为什么不能用本单实付金额：改签订单的 {@code paid_amount} 只承载「本次改签需实际支付
     * 的金额」（价差 + 改签费），可能为 0。若以它为基数，用户把改签后的新订单再退票时只能退回
     * 0 元，而原订单已被置为 CHANGED 无法再退——已付票款凭空蒸发（D-15）。连续改签时把
     * 「上次补的差价」当成票面价，还会重复收费（D-17）。</p>
     *
     * <p>V72 起 {@code ticket_value} 是唯一真相（废弃列 {@code price} 已从实体与数据库删除，
     * 不再有回退路径）。</p>
     *
     * <p>普通订单的 {@code ticket_value} 存的是「打折前票面价」，与实付的差额是优惠金额；
     * 退款必须按用户实付计算手续费，否则会按原价多退。因此当订单带优惠
     * （{@code discount > 0}）时仍返回实付金额：改签订单没有优惠，此时票面价才是用户真正
     * 持有的价值。</p>
     */
    private BigDecimal resolveTicketValue(Order order) {
        return order.resolveTicketValue();
    }

    /**
     * 解析「本单实付金额」。
     *
     * <p>优先取 {@code paid_amount} 列（V71 拆分后的权威列）；历史数据 / 测试构造的对象该列
     * 为空时回退到废弃列 {@code price}。支付金额、收入统计、里程累计都应经由此方法取数。</p>
     */
    private BigDecimal paidAmountOf(Order order) {
        return order.resolvePaidAmount();
    }

    /**
     * Calculate refund fee based on time until departure.
     *  > 24h: 0%
     *  2-24h: 10%
     *  < 2h: 20%
     *  After departure: 50%
     */
    private BigDecimal calculateRefundFee(BigDecimal price, LocalDateTime departureTime) {
        long hoursUntilDeparture = Duration.between(LocalDateTime.now(), departureTime).toHours();

        double feeRate;
        if (hoursUntilDeparture > HOURS_24_THRESHOLD) {
            feeRate = 0.0;
        } else if (hoursUntilDeparture >= 2) {
            feeRate = REFUND_FEE_RATE_2_TO_24H;
        } else if (hoursUntilDeparture >= 0) {
            feeRate = REFUND_FEE_RATE_UNDER_2H;
        } else {
            feeRate = REFUND_FEE_RATE_AFTER_DEPARTURE;
        }

        return price.multiply(BigDecimal.valueOf(feeRate))
                .setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Calculate change fee based on time until departure.
     *  > 24h: 0%
     *  2-24h: 5%
     *  < 2h: 10%
     *  After departure: not allowed (checked earlier)
     */
    private BigDecimal calculateChangeFee(BigDecimal price, LocalDateTime departureTime) {
        long hoursUntilDeparture = Duration.between(LocalDateTime.now(), departureTime).toHours();

        double feeRate;
        if (hoursUntilDeparture > HOURS_24_THRESHOLD) {
            feeRate = 0.0;
        } else if (hoursUntilDeparture >= 2) {
            feeRate = CHANGE_FEE_RATE_2_TO_24H;
        } else {
            feeRate = CHANGE_FEE_RATE_UNDER_2H;
        }

        return price.multiply(BigDecimal.valueOf(feeRate))
                .setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Apply ticket-type discount to the seat fare.
     * ADULT = full price (1.0), CHILD = 50% (0.5), INFANT = 10% (0.1).
     * Returns the discounted fare; for unknown/null types defaults to ADULT (1.0).
     */
    private BigDecimal applyTicketTypeDiscount(String ticketType, BigDecimal fare) {
        if (fare == null) {
            return BigDecimal.ZERO;
        }
        String tt = ticketType != null ? ticketType : "ADULT";
        double rate = 1.0;
        if ("CHILD".equals(tt)) {
            rate = CHILD_TICKET_RATE;
        } else if ("INFANT".equals(tt)) {
            rate = INFANT_TICKET_RATE;
        }
        return fare.multiply(BigDecimal.valueOf(rate)).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Convert a Page of Order entities to a Page of OrderVOs, preserving
     * pagination metadata (total, current page, size) while batch-converting
     * the records to avoid N+1 queries.
     */
    private Page<OrderVO> convertToVOPage(Page<Order> orderPage) {
        List<OrderVO> vos = toOrderVOList(orderPage.getRecords());
        Page<OrderVO> voPage = new Page<>(orderPage.getCurrent(), orderPage.getSize());
        voPage.setTotal(orderPage.getTotal());
        voPage.setRecords(vos);
        return voPage;
    }

    /**
     * Convert Order entity to OrderVO with joined data.
     * Delegates to batch-conversion to reuse cached airline/airport/seat lookups,
     * eliminating N+1 query problem for single order conversion.
     */
    private OrderVO toOrderVO(Order order) {
        List<OrderVO> list = toOrderVOList(Collections.singletonList(order));
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * Batch version: convert a list of Orders to OrderVOs using bulk queries
     * to avoid N+1 at the caller level.
     * <p>
     * Instead of each order issuing 6 individual selectById calls, this method
     * collects all referenced entity IDs and queries them in bulk.
     */
    List<OrderVO> toOrderVOList(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return Collections.emptyList();
        }

        // Collect all referenced IDs
        Set<Long> flightIds = new HashSet<>();
        Set<Long> seatIds = new HashSet<>();
        for (Order o : orders) {
            if (o.getFlightId() != null) {
                flightIds.add(o.getFlightId());
            }
            if (o.getSeatId() != null) {
                seatIds.add(o.getSeatId());
            }
        }

        // Bulk query flights
        Map<Long, Flight> flightMap = flightIds.isEmpty()
                ? Collections.emptyMap()
                : flightMapper.selectBatchIds(flightIds)
                .stream().collect(Collectors.toMap(Flight::getId, f -> f));

        // Collect airline/airport IDs from flights
        Set<Long> airlineIds = new HashSet<>();
        Set<Long> airportIds = new HashSet<>();
        for (Flight f : flightMap.values()) {
            if (f.getAirlineId() != null) {
                airlineIds.add(f.getAirlineId());
            }
            if (f.getDepartureAirportId() != null) {
                airportIds.add(f.getDepartureAirportId());
            }
            if (f.getArrivalAirportId() != null) {
                airportIds.add(f.getArrivalAirportId());
            }
        }

        // Bulk query airlines, airports
        Map<Long, Airline> airlineMap = airlineIds.isEmpty()
                ? Collections.emptyMap()
                : airlineMapper.selectBatchIds(airlineIds)
                .stream().collect(Collectors.toMap(Airline::getId, a -> a));

        Map<Long, Airport> airportMap = airportIds.isEmpty()
                ? Collections.emptyMap()
                : airportMapper.selectBatchIds(airportIds)
                .stream().collect(Collectors.toMap(Airport::getId, a -> a));

        // Bulk query seats
        Map<Long, Seat> seatMap = seatIds.isEmpty()
                ? Collections.emptyMap()
                : seatMapper.selectBatchIds(seatIds)
                .stream().collect(Collectors.toMap(Seat::getId, s -> s));

        // Collect cabin class IDs from seats
        Set<Long> cabinClassIds = new HashSet<>();
        for (Seat s : seatMap.values()) {
            if (s.getCabinClassId() != null) {
                cabinClassIds.add(s.getCabinClassId());
            }
        }

        // Bulk query cabin classes
        Map<Long, CabinClass> cabinClassMap = cabinClassIds.isEmpty()
                ? Collections.emptyMap()
                : cabinClassMapper.selectBatchIds(cabinClassIds)
                .stream().collect(Collectors.toMap(CabinClass::getId, c -> c));

        // Assemble VOs
        return assembleOrderVOs(orders, flightMap, airlineMap, airportMap, seatMap, cabinClassMap);
    }

    /**
     * Assemble OrderVO list from orders and pre-loaded entity maps.
     */
    private List<OrderVO> assembleOrderVOs(List<Order> orders,
                                           Map<Long, Flight> flightMap,
                                           Map<Long, Airline> airlineMap,
                                           Map<Long, Airport> airportMap,
                                           Map<Long, Seat> seatMap,
                                           Map<Long, CabinClass> cabinClassMap) {
        List<OrderVO> result = new ArrayList<>(orders.size());
        for (Order order : orders) {
            OrderVO vo = new OrderVO();
            vo.setId(order.getId());
            vo.setOrderNo(order.getOrderNo());
            vo.setUserId(order.getUserId());
            vo.setFlightId(order.getFlightId());
            vo.setSeatId(order.getSeatId());
            vo.setPassengerName(order.getPassengerName());
            vo.setPassengerIdCard(DataMaskingUtil.maskIdCard(order.getPassengerIdCard()));
            vo.setPassengerPhone(DataMaskingUtil.maskPhone(order.getPassengerPhone()));
            vo.setTicketType(order.getTicketType());
            vo.setContactName(order.getContactName());
            vo.setContactPhone(order.getContactPhone());
            vo.setContactEmail(order.getContactEmail());
            vo.setCouponId(order.getCouponId());
            vo.setCouponAmount(order.getCouponAmount());
            // V71：对外透出的 price 保持「本单实付」语义（前端统计/展示均按此口径），
            // 数据源改为 paid_amount，回退废弃列 price。
            vo.setPrice(paidAmountOf(order));
            vo.setDiscount(order.getDiscount());
            if (order.getOriginalPrice() != null) {
                // 改签新订单的实付只是价差（可能为 0），originalPrice 才是真实票面价，
                // 直接透出，否则前端在改签订单上看到的是 ¥0 票价。
                vo.setOriginalPrice(order.getOriginalPrice());
            } else if (order.getDiscount() != null && order.getDiscount().compareTo(BigDecimal.ZERO) > 0) {
                vo.setOriginalPrice(paidAmountOf(order).add(order.getDiscount()));
            }
            vo.setTicketTypeDiscount(order.getTicketTypeDiscount());
            vo.setStatus(order.getStatus());
            vo.setCreatedAt(order.getCreatedAt());
            vo.setPaidAt(order.getPaidAt());
            vo.setRefundedAt(order.getRefundedAt());
            vo.setGroupOrderNo(order.getGroupOrderNo());
            vo.setGroupId(order.getGroupId());
            // 管理员备注：此前组装 VO 时遗漏，导致列表/详情接口恒返回 null，
            // 管理员保存备注后无法回显（数据已落库但不可见）。
            vo.setAdminRemark(order.getAdminRemark());

            // Flight info from cache
            Flight flight = order.getFlightId() != null ? flightMap.get(order.getFlightId()) : null;
            if (flight != null) {
                vo.setFlightNo(flight.getFlightNo());
                vo.setDepartureTime(flight.getDepartureTime());
                vo.setArrivalTime(flight.getArrivalTime());

                Airline airline = airlineMap.get(flight.getAirlineId());
                if (airline != null) {
                    vo.setAirlineName(airline.getName());
                }

                Airport depAirport = airportMap.get(flight.getDepartureAirportId());
                if (depAirport != null) {
                    vo.setDepartureCity(depAirport.getCity());
                    vo.setDepartureAirportCode(depAirport.getCode());
                }

                Airport arrAirport = airportMap.get(flight.getArrivalAirportId());
                if (arrAirport != null) {
                    vo.setArrivalCity(arrAirport.getCity());
                    vo.setArrivalAirportCode(arrAirport.getCode());
                }
            }

            // Seat info from cache
            Seat seat = order.getSeatId() != null ? seatMap.get(order.getSeatId()) : null;
            if (seat != null) {
                vo.setSeatNo(seat.getSeatNo());
                CabinClass cabin = cabinClassMap.get(seat.getCabinClassId());
                if (cabin != null) {
                    vo.setCabinClassName(cabin.getName());
                }
            }

            result.add(vo);
        }
        return result;
    }

    /**
     * 记录审计日志（不抛异常，失败仅告警）。
     */
    private void logAudit(String action, String targetType, Long targetId, String detail,
                          String beforeValue, String afterValue, String status) {
        try {
            AuditLog auditLog = new AuditLog();
            auditLog.setUserId(null);
            auditLog.setUsername("system");
            auditLog.setAction(action);
            auditLog.setTargetType(targetType);
            auditLog.setTargetId(targetId);
            auditLog.setDetail(detail);
            auditLog.setBeforeValue(beforeValue);
            auditLog.setAfterValue(afterValue);
            auditLog.setStatus(status);
            auditLog.setIpAddress("system");
            auditLog.setCreatedAt(LocalDateTime.now());
            auditLogMapper.insert(auditLog);
        } catch (Exception e) {
            log.warn("Failed to log audit: {}", e.getMessage());
        }
    }
}
