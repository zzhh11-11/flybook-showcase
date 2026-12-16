package com.flight.controller;

import com.flight.dto.request.ValidateCouponRequest;
import com.flight.dto.response.CouponVO;
import com.flight.dto.response.Result;
import com.flight.dto.response.ValidateCouponVO;
import com.flight.service.CouponService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

import static com.flight.util.SecurityUtil.getCurrentUserId;

/**
 * 优惠券查询与校验接口。
 */
@RestController
@RequestMapping("/api/coupons")
@RequiredArgsConstructor
@Slf4j
public class CouponController {

    private final CouponService couponService;

    /**
     * 查询当前用户可用优惠券列表。
     *
     * @param flightId 航班 ID
     * @param amount   订单金额
     * @return 可用优惠券列表
     */
    @GetMapping("/available")
    public Result<List<CouponVO>> available(@RequestParam Long flightId,
                                            @RequestParam BigDecimal amount) {
        Long userId = getCurrentUserId();
        return Result.ok(couponService.getAvailableCoupons(userId, flightId, amount));
    }

    /**
     * 校验优惠券是否可用。
     *
     * @param req 校验请求（code/flightId/amount）
     * @return 校验结果
     */
    @PostMapping("/validate")
    public Result<ValidateCouponVO> validate(@Valid @RequestBody ValidateCouponRequest req) {
        Long userId = getCurrentUserId();
        return Result.ok(couponService.validateCoupon(userId, req.getCode(), req.getFlightId(), req.getAmount()));
    }
}