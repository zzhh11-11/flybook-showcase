package com.flight.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flight.entity.PaymentDeadLetter;
import com.flight.mapper.PaymentDeadLetterMapper;
import com.flight.service.PaymentService;
import com.flight.util.PageParamValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/payment/dead-letter")
@RequiredArgsConstructor
@Slf4j
@PreAuthorize("hasRole('ADMIN')")
public class PaymentDeadLetterController {

    private final PaymentDeadLetterMapper paymentDeadLetterMapper;
    private final PaymentService paymentService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 死信列表(分页 + 筛选)
     */
    @GetMapping
    public IPage<PaymentDeadLetter> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String failureReason,
            @RequestParam(required = false) String outTradeNo) {
        PageParamValidator.validate(page, size);
        Page<PaymentDeadLetter> p = new Page<>(page, size);
        LambdaQueryWrapper<PaymentDeadLetter> wrapper = new LambdaQueryWrapper<PaymentDeadLetter>()
            .orderByDesc(PaymentDeadLetter::getCreatedAt);
        if (failureReason != null && !failureReason.isBlank()) {
            wrapper.eq(PaymentDeadLetter::getFailureReason, failureReason);
        }
        if (outTradeNo != null && !outTradeNo.isBlank()) {
            wrapper.eq(PaymentDeadLetter::getOutTradeNo, outTradeNo);
        }
        return paymentDeadLetterMapper.selectPage(p, wrapper);
    }

    /**
     * 手动重放死信
     */
    @PostMapping("/{id}/replay")
    public ResponseEntity<?> replay(@PathVariable Long id) {
        PaymentDeadLetter deadLetter = paymentDeadLetterMapper.selectById(id);
        if (deadLetter == null) {
            return ResponseEntity.notFound().build();
        }

        String replayStatus = "SUCCESS";
        String replayError = null;

        try {
            // 解析原始 params
            Map<String, String> params = null;
            if (deadLetter.getRawParams() != null && !deadLetter.getRawParams().isBlank()) {
                params = objectMapper.readValue(deadLetter.getRawParams(),
                    new TypeReference<Map<String, String>>() {});
            }

            // 根据失败原因决定重放方式
            if (PaymentDeadLetter.REASON_SIGN_VERIFY_FAILED.equals(deadLetter.getFailureReason()) && params != null) {
                // 验签失败:重新走完整 handlePaymentNotify(会重新验签)
                String result = paymentService.handlePaymentNotify(deadLetter.getChannel(), params);
                if (!"success".equals(result)) {
                    throw new RuntimeException("Replay handlePaymentNotify returned: " + result);
                }
            } else {
                // 其他原因(金额不匹配/记录不存在/STUCK_PROCESSING):重新查询对账
                // 对于 STUCK_PROCESSING,重置 retryCount 后由对账任务重新处理
                if (PaymentDeadLetter.REASON_STUCK_PROCESSING.equals(deadLetter.getFailureReason())) {
                    paymentService.resetReconcileRetryCount(deadLetter.getOutTradeNo());
                    // 触发一次对账查询
                    paymentService.reconcileProcessingOrders();
                } else {
                    // AMOUNT_MISMATCH / RECORD_NOT_FOUND: 重新触发回调处理
                    // 这种情况通常需要人工核实后修改数据,重放可能再次失败
                    if (params != null) {
                        String result = paymentService.handlePaymentNotify(deadLetter.getChannel(), params);
                        if (!"success".equals(result)) {
                            throw new RuntimeException("Replay returned: " + result);
                        }
                    } else {
                        throw new RuntimeException("Cannot replay: raw_params is null");
                    }
                }
            }

            // 重置 retryCount(如果原记录还存在)
            try {
                paymentService.resetReconcileRetryCount(deadLetter.getOutTradeNo());
            } catch (Exception ignored) {
                log.debug("resetReconcileRetryCount failed for {}", deadLetter.getOutTradeNo(), ignored);
            }

        } catch (Exception e) {
            replayStatus = "FAILED";
            replayError = e.getMessage();
            log.error("Dead letter replay failed: id={}, outTradeNo={}", id, deadLetter.getOutTradeNo(), e);
        }

        // 更新死信记录
        int newReplayCount = (deadLetter.getReplayCount() == null ? 0 : deadLetter.getReplayCount()) + 1;
        paymentDeadLetterMapper.update(null, new LambdaUpdateWrapper<PaymentDeadLetter>()
            .eq(PaymentDeadLetter::getId, id)
            .set(PaymentDeadLetter::getReplayCount, newReplayCount)
            .set(PaymentDeadLetter::getReplayStatus, replayStatus)
            .set(PaymentDeadLetter::getReplayError, replayError)
            .set(PaymentDeadLetter::getReplayedAt, LocalDateTime.now()));

        Map<String, Object> response = new HashMap<>();
        response.put("replayStatus", replayStatus);
        response.put("replayCount", newReplayCount);
        if (replayError != null) {
            response.put("replayError", replayError);
        }
        return ResponseEntity.ok(response);
    }
}