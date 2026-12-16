package com.flight.controller;

import com.flight.dto.response.PaymentVO;
import com.flight.dto.response.Result;
import com.flight.entity.Order;
import com.flight.exception.BadRequestException;
import com.flight.exception.ForbiddenException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.OrderMapper;
import com.flight.service.PaymentService;
import com.flight.service.payment.PaymentRouter;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.flight.util.SecurityUtil.getCurrentUserId;

@RestController
@RequestMapping("/api/pay")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final PaymentRouter paymentRouter;
    private final OrderMapper orderMapper;

    /**
     * Process payment via the specified channel.
     * Channel must be explicitly specified; MOCK is not available as a default.
     *
     * @param orderId the order to pay
     * @param body    map containing required "channel" field (ALIPAY / WECHAT / SIMULATED)
     * @return payment result with transaction number, time, amount, channel
     */
    @PostMapping("/{orderId}")
    public Result<PaymentVO> pay(@PathVariable Long orderId, @RequestBody Map<String, String> body) {
        Long userId = getCurrentUserId();
        // 订单所有权校验前置（熔断器之前）：确保 fallback 路径也受保护
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new ResourceNotFoundException("订单不存在");
        }
        if (!order.getUserId().equals(userId)) {
            throw new ForbiddenException("无权操作此订单");
        }
        String channel = body.get("channel");
        if (channel == null || channel.isBlank()) {
            throw new BadRequestException("支付渠道不能为空，请指定 channel (ALIPAY / WECHAT / SIMULATED)");
        }
        if ("MOCK".equalsIgnoreCase(channel)) {
            throw new BadRequestException("MOCK 支付渠道不可用，请使用 SIMULATED 或其他支付方式");
        }
        PaymentVO result = paymentService.processPayment(orderId, userId, channel.toUpperCase(Locale.ROOT));
        return Result.ok(result);
    }

    /**
     * Get the list of available payment channels with display labels.
     */
    @GetMapping("/channels")
    public Result<List<PaymentRouter.ChannelInfo>> getChannels() {
        return Result.ok(paymentRouter.getChannels());
    }
}