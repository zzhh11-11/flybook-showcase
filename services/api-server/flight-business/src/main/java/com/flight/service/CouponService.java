package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.dto.response.CouponVO;
import com.flight.dto.response.ValidateCouponVO;
import com.flight.entity.Coupon;
import com.flight.entity.UserCoupon;
import com.flight.mapper.CouponMapper;
import com.flight.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 优惠券服务：查询可用优惠券、校验优惠券、原子扣减/释放。
 *
 * <p>分布式扣减使用 Redisson 可重入锁（key: {@code coupon:lock:{couponId}}），
 * 锁内通过条件 UPDATE 实现 issued_count 与 user_coupons.status 的原子状态机迁移。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponService {

    private static final String LOCK_KEY_PREFIX = "coupon:lock:";
    private static final long LOCK_WAIT_SECONDS = 5;
    private static final long LOCK_LEASE_SECONDS = 10;

    private final CouponMapper couponMapper;
    private final UserCouponMapper userCouponMapper;
    private final RedissonClient redissonClient;
    private final JdbcTemplate jdbcTemplate;

    /**
     * 查询用户当前可用优惠券列表。
     *
     * @param userId   用户 ID
     * @param flightId 航班 ID（用于航线过滤）
     * @param amount   当前订单金额（用于最低消费过滤）
     * @return 可用优惠券 VO 列表
     */
    public List<CouponVO> getAvailableCoupons(Long userId, Long flightId, BigDecimal amount) {
        if (userId == null) {
            return Collections.emptyList();
        }

        // 查询用户未使用的优惠券记录
        List<UserCoupon> userCoupons = userCouponMapper.selectList(
                new LambdaQueryWrapper<UserCoupon>()
                        .eq(UserCoupon::getUserId, userId)
                        .eq(UserCoupon::getStatus, "UNUSED"));
        if (userCoupons.isEmpty()) {
            return Collections.emptyList();
        }

        List<Long> couponIds = userCoupons.stream()
                .map(UserCoupon::getCouponId)
                .distinct()
                .collect(Collectors.toList());

        // 查询对应的有效优惠券
        LocalDateTime now = LocalDateTime.now();
        List<Coupon> coupons = couponMapper.selectList(
                new LambdaQueryWrapper<Coupon>()
                        .in(Coupon::getId, couponIds)
                        .eq(Coupon::getStatus, "ACTIVE")
                        .le(Coupon::getValidFrom, now)
                        .ge(Coupon::getValidTo, now));
        if (coupons.isEmpty()) {
            return Collections.emptyList();
        }

        // 获取当前航线（如 PEK-SHA）
        String route = getRoute(flightId);

        BigDecimal amt = amount != null ? amount : BigDecimal.ZERO;
        List<CouponVO> result = new ArrayList<>();
        for (Coupon c : coupons) {
            // 最低消费过滤
            if (c.getMinAmount() != null && amt.compareTo(c.getMinAmount()) < 0) {
                continue;
            }
            // 航线过滤：applicableRoutes 为空=全航线；否则需包含当前航线
            if (!isRouteApplicable(c.getApplicableRoutes(), route)) {
                continue;
            }
            result.add(toCouponVO(c));
        }
        return result;
    }

    /**
     * 校验优惠券是否可用于当前订单。
     *
     * @param userId   用户 ID
     * @param code     优惠券码
     * @param flightId 航班 ID
     * @param amount   订单金额（票价）
     * @return 校验结果 VO
     */
    public ValidateCouponVO validateCoupon(Long userId, String code, Long flightId, BigDecimal amount) {
        if (code == null || code.trim().isEmpty()) {
            return ValidateCouponVO.builder().valid(false).reason("优惠券码不能为空").build();
        }

        Coupon coupon = couponMapper.selectOne(
                new LambdaQueryWrapper<Coupon>().eq(Coupon::getCode, code));
        if (coupon == null) {
            return ValidateCouponVO.builder().valid(false).reason("优惠券不存在").build();
        }

        if (!"ACTIVE".equals(coupon.getStatus())) {
            return ValidateCouponVO.builder().valid(false).reason("优惠券已失效").build();
        }

        LocalDateTime now = LocalDateTime.now();
        if (coupon.getValidFrom() != null && now.isBefore(coupon.getValidFrom())
                || coupon.getValidTo() != null && now.isAfter(coupon.getValidTo())) {
            return ValidateCouponVO.builder().valid(false).reason("优惠券不在有效期").build();
        }

        if (coupon.getTotalCount() != null && coupon.getIssuedCount() != null
                && coupon.getIssuedCount() >= coupon.getTotalCount()) {
            return ValidateCouponVO.builder().valid(false).reason("优惠券已领完").build();
        }

        BigDecimal amt = amount != null ? amount : BigDecimal.ZERO;
        if (coupon.getMinAmount() != null && amt.compareTo(coupon.getMinAmount()) < 0) {
            return ValidateCouponVO.builder()
                    .valid(false)
                    .reason("未满最低消费" + coupon.getMinAmount().toPlainString() + "元")
                    .build();
        }

        String route = getRoute(flightId);
        if (!isRouteApplicable(coupon.getApplicableRoutes(), route)) {
            return ValidateCouponVO.builder().valid(false).reason("优惠券不适用于该航线").build();
        }

        // 校验用户是否持有该优惠券且未使用
        Long ucCount = userCouponMapper.selectCount(
                new LambdaQueryWrapper<UserCoupon>()
                        .eq(UserCoupon::getUserId, userId)
                        .eq(UserCoupon::getCouponId, coupon.getId())
                        .eq(UserCoupon::getStatus, "UNUSED"));
        if (ucCount == null || ucCount == 0) {
            return ValidateCouponVO.builder().valid(false).reason("您没有该优惠券").build();
        }

        BigDecimal discountAmount = calculateDiscount(coupon, amt);
        return ValidateCouponVO.builder()
                .valid(true)
                .couponId(coupon.getId())
                .discountAmount(discountAmount)
                .description(buildDescription(coupon))
                .build();
    }

    /**
     * 原子扣减优惠券：在 Redisson 分布式锁内通过条件 UPDATE 完成
     * issued_count+1 与 user_coupons.status=USED 的状态迁移。
     *
     * <p>任一 UPDATE 影响行数为 0 即抛出 CONFLICT 异常，事务回滚。</p>
     *
     * @param userId   用户 ID
     * @param couponId 优惠券 ID
     * @param orderId  关联订单 ID
     * @return true 表示扣减成功
     */
    @Transactional
    public boolean validateAndLock(Long userId, Long couponId, Long orderId) {
        String lockKey = LOCK_KEY_PREFIX + couponId;
        RLock lock = redissonClient.getLock(lockKey);
        boolean acquired;
        try {
            acquired = lock.tryLock(LOCK_WAIT_SECONDS, LOCK_LEASE_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.CONFLICT, "优惠券扣减被中断");
        }
        if (!acquired) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "优惠券正在被其他请求处理，请稍后重试");
        }

        try {
            // 原子扣减库存：issued_count < total_count 才能 +1
            int rows = jdbcTemplate.update(
                    "UPDATE coupons SET issued_count = issued_count + 1 WHERE id = ? AND issued_count < total_count",
                    couponId);
            if (rows == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "优惠券已被使用");
            }

            // 原子标记用户优惠券为已使用
            int ucRows = jdbcTemplate.update(
                    "UPDATE user_coupons SET status = 'USED', used_order_id = ?, used_at = NOW() "
                            + "WHERE user_id = ? AND coupon_id = ? AND status = 'UNUSED'",
                    orderId, userId, couponId);
            if (ucRows == 0) {
                // 此时 issued_count 已 +1，由 @Transactional 回滚
                throw new ResponseStatusException(HttpStatus.CONFLICT, "优惠券已被使用");
            }

            return true;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 释放优惠券：订单创建失败或取消/退款时回滚优惠券状态。
     *
     * @param userId   用户 ID
     * @param couponId 优惠券 ID
     * @param orderId  关联订单 ID
     */
    @Transactional
    public void releaseCoupon(Long userId, Long couponId, Long orderId) {
        if (couponId == null) {
            return;
        }
        try {
            jdbcTemplate.update(
                    "UPDATE user_coupons SET status = 'UNUSED', used_order_id = NULL, used_at = NULL "
                            + "WHERE user_id = ? AND coupon_id = ? AND used_order_id = ?",
                    userId, couponId, orderId);
            jdbcTemplate.update(
                    "UPDATE coupons SET issued_count = issued_count - 1 WHERE id = ? AND issued_count > 0",
                    couponId);
        } catch (Exception e) {
            log.warn("释放优惠券失败 userId={}, couponId={}, orderId={}: {}", userId, couponId, orderId, e.getMessage());
        }
    }

    // ===== 内部辅助方法 =====

    /**
     * 通过航班 ID 查询航线字符串（如 PEK-SHA）。
     * 使用 JdbcTemplate 单次 JOIN 查询，避免加载实体。
     */
    private String getRoute(Long flightId) {
        if (flightId == null) {
            return null;
        }
        try {
            List<String> codes = jdbcTemplate.query(
                    "SELECT dep.code, arr.code FROM flights f "
                            + "JOIN airports dep ON f.departure_airport_id = dep.id "
                            + "JOIN airports arr ON f.arrival_airport_id = arr.id "
                            + "WHERE f.id = ?",
                    (rs, rowNum) -> rs.getString(1) + "-" + rs.getString(2),
                    flightId);
            return codes.isEmpty() ? null : codes.get(0);
        } catch (Exception e) {
            log.warn("查询航线失败 flightId={}: {}", flightId, e.getMessage());
            return null;
        }
    }

    /**
     * 判断优惠券是否适用于指定航线。
     * applicableRoutes 为空=全航线适用；否则按逗号分隔匹配。
     */
    private boolean isRouteApplicable(String applicableRoutes, String route) {
        if (applicableRoutes == null || applicableRoutes.trim().isEmpty()) {
            return true;
        }
        if (route == null) {
            return false;
        }
        return Arrays.stream(applicableRoutes.split(","))
                .map(String::trim)
                .anyMatch(route::equalsIgnoreCase);
    }

    /**
     * 计算抵扣金额。
     * FIXED: 直接取 value；PERCENT: amount * value / 100。
     */
    private BigDecimal calculateDiscount(Coupon coupon, BigDecimal amount) {
        if (coupon.getValue() == null) {
            return BigDecimal.ZERO;
        }
        if ("PERCENT".equals(coupon.getType())) {
            if (amount == null || amount.compareTo(BigDecimal.ZERO) == 0) {
                return BigDecimal.ZERO;
            }
            return amount.multiply(coupon.getValue())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        }
        // FIXED
        return coupon.getValue();
    }

    private String buildDescription(Coupon coupon) {
        if (coupon.getValue() == null) {
            return coupon.getName();
        }
        if ("PERCENT".equals(coupon.getType())) {
            return coupon.getValue().toPlainString() + "%折扣";
        }
        return "立减" + coupon.getValue().toPlainString() + "元";
    }

    private CouponVO toCouponVO(Coupon c) {
        return CouponVO.builder()
                .id(c.getId())
                .code(c.getCode())
                .name(c.getName())
                .type(c.getType())
                .value(c.getValue())
                .minAmount(c.getMinAmount())
                .validFrom(c.getValidFrom())
                .validTo(c.getValidTo())
                .applicableRoutes(c.getApplicableRoutes())
                .description(buildDescription(c))
                .build();
    }
}