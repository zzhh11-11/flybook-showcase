package com.flight.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MetricsConfig {

    private static final double PERCENTILE_MEDIAN = 0.5;
    private static final double PERCENTILE_95TH = 0.95;
    private static final double PERCENTILE_99TH = 0.99;

    // ===== 订单指标 =====

    /**
     * WIRING REQUIRED: Inject into OrderService.createOrder() / createOrders().
     * Increment after successful orderMapper.insert(order).
     */
    @Bean
    public Counter orderCreatedCounter(MeterRegistry registry) {
        return Counter.builder("flight.orders.created")
                .description("Total number of orders created")
                .register(registry);
    }

    /**
     * WIRING REQUIRED: Inject into PaymentService.handlePaymentCallback().
     * Increment when status == "SUCCESS".
     */
    @Bean
    public Counter orderPaidCounter(MeterRegistry registry) {
        return Counter.builder("flight.orders.payment")
                .tag("status", "success")
                .description("Total number of successful payments")
                .register(registry);
    }

    /**
     * WIRING REQUIRED: Inject into PaymentService.handlePaymentCallback().
     * Increment when status == "FAILED".
     */
    @Bean
    public Counter orderPaymentFailedCounter(MeterRegistry registry) {
        return Counter.builder("flight.orders.payment")
                .tag("status", "failed")
                .description("Total number of failed payments")
                .register(registry);
    }

    /**
     * WIRING REQUIRED: Inject into OrderService.refundOrder().
     * Increment after successful refund processing.
     */
    @Bean
    public Counter orderRefundCounter(MeterRegistry registry) {
        return Counter.builder("flight.orders.refund")
                .description("Total number of refunds")
                .register(registry);
    }

    /**
     * WIRING REQUIRED: Inject into OrderService.changeOrder().
     * Increment after successful ticket change.
     */
    @Bean
    public Counter orderChangeCounter(MeterRegistry registry) {
        return Counter.builder("flight.orders.change")
                .description("Total number of ticket changes")
                .register(registry);
    }

    // ===== 搜索指标 =====

    /**
     * WIRING REQUIRED: Inject into FlightService.searchFlights().
     * Increment on each search invocation.
     */
    @Bean
    public Counter searchCounter(MeterRegistry registry) {
        return Counter.builder("flight.search.qps")
                .description("Number of flight searches")
                .register(registry);
    }

    // ===== 座位指标 =====
    // NOTE: MetricsAspect already creates/flushes this metric via @Around on
    // SeatService.lockSeat(). This bean is a duplicate and may double-report.
    // Remove either this bean or the MetricsAspect manual Counter creation.
    @Bean
    public Counter seatContentionCounter(MeterRegistry registry) {
        return Counter.builder("flight.seat.contention")
                .description("Seat lock contention count")
                .register(registry);
    }

    // ===== 用户指标 =====

    /**
     * WIRED: Injected into AuthController.login() (line 68: userLoginCounter.increment()).
     */
    @Bean
    public Counter userLoginCounter(MeterRegistry registry) {
        return Counter.builder("flight.users.active")
                .tag("action", "login")
                .description("User login count")
                .register(registry);
    }

    // ===== 性能指标 =====

    /**
     * WIRING REQUIRED: Inject into OrderService.createOrder().
     * Wrap order creation logic with timer.record(() -> { ... }).
     */
    @Bean
    public Timer orderProcessingTimer(MeterRegistry registry) {
        return Timer.builder("flight.order.processing.time")
                .description("Time taken to process an order")
                .publishPercentiles(PERCENTILE_MEDIAN, PERCENTILE_95TH, PERCENTILE_99TH)
                .register(registry);
    }
}
