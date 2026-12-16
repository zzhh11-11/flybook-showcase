package com.flight.controller;

import com.flight.dto.request.ExchangeRequest;
import com.flight.dto.response.Result;
import com.flight.entity.ExchangeItem;
import com.flight.service.MemberService;
import com.flight.util.SecurityUtil;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 会员中心接口：等级配置、兑换商品查询、积分兑换。
 */
@RestController
@RequestMapping("/api/member")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
public class MemberController {

    private final MemberService memberService;

    /**
     * 获取会员等级配置列表（4 个等级的完整权益配置）。
     */
    @GetMapping("/config")
    public Result<List<Map<String, Object>>> getLevelConfig() {
        return Result.ok(memberService.getLevelConfigList());
    }

    /**
     * 获取可兑换商品列表（仅返回上架且有库存的商品）。
     */
    @GetMapping("/exchange-items")
    public Result<List<ExchangeItem>> getExchangeItems() {
        return Result.ok(memberService.getExchangeItems());
    }

    /**
     * 积分兑换。
     * <p>
     * 业务校验失败（商品不存在/已下架、库存不足、里程余额不足）返回 400；
     * 重复提交返回 409（由 ResponseStatusException 直接抛出）。
     * </p>
     */
    @PostMapping("/exchange")
    public Result<Map<String, Object>> exchange(@Valid @RequestBody ExchangeRequest request) {
        Long userId = SecurityUtil.getCurrentUserId();
        try {
            String orderNo = memberService.exchange(userId, request);
            Map<String, Object> result = new HashMap<>();
            result.put("orderNo", orderNo);
            result.put("status", "SUCCESS");
            return Result.ok(result);
        } catch (IllegalStateException e) {
            // 业务校验失败：库存不足、余额不足、商品不存在等
            return Result.fail(e.getMessage());
        }
        // ResponseStatusException(CONFLICT) 不在此捕获，由框架直接返回 409
    }
}
