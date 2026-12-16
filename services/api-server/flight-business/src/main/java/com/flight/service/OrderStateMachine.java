package com.flight.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 订单状态机 — 校验状态流转是否合法
 * 不引入 Spring Statemachine 的重量级框架，使用轻量枚举校验
 * 未来可替换为 Spring Statemachine / Cola StateMachine
 */
@Slf4j
@Service
public class OrderStateMachine {

    /**
     * 校验状态转换是否允许
     * @return true 允许转换，false 不允许
     */
    public boolean canTransition(String currentStateStr, OrderEvent event) {
        try {
            OrderState current = OrderState.valueOf(currentStateStr);
            return current.canTransitionTo(event);
        } catch (IllegalArgumentException e) {
            log.warn("Unknown order state: {}", currentStateStr);
            return false;
        }
    }

    /**
     * 执行状态转换
     * @return 新状态字符串
     * @throws IllegalStateException 如果转换不允许
     */
    public String transition(String currentStateStr, OrderEvent event) {
        if (!canTransition(currentStateStr, event)) {
            throw new IllegalStateException(
                    String.format("订单状态不允许转换: %s → %s", currentStateStr, event));
        }
        String newState = switch (event) {
            case PAY -> "PAID";
            case CANCEL -> "CANCELLED";
            case REQUEST_REFUND -> "REFUND_PENDING";
            case REFUND -> "REFUNDED";
            case CHANGE -> "CHANGED";
            case REJECT_REFUND -> "REFUND_REJECTED";
        };
        log.debug("Order state transition: {} → {}", currentStateStr, newState);
        return newState;
    }
}
