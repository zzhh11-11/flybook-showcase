package com.flight.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Aspect
@Component
@Slf4j
public class MetricsAspect {

    private static final long NANOS_PER_MILLI = 1_000_000L;

    private final Counter seatContentionCounter;
    private final Timer orderProcessingTimer;

    public MetricsAspect(Counter seatContentionCounter, Timer orderProcessingTimer) {
        this.seatContentionCounter = seatContentionCounter;
        this.orderProcessingTimer = orderProcessingTimer;
    }

    /**
     * 监控座位锁定失败（表示并发竞争）
     */
    @Around("execution(* com.flight.service.SeatService.lockSeat(..))")
    @SuppressWarnings("checkstyle:IllegalThrows")
    public Object monitorSeatLock(ProceedingJoinPoint pjp) throws Throwable {
        try {
            Object result = pjp.proceed();
            if (result instanceof Integer && result.equals(0)) {
                seatContentionCounter.increment();
                log.debug("Seat lock contention detected");
            }
            return result;
        } catch (Exception e) {
            if (e.getMessage() != null && e.getMessage().contains("其他用户")) {
                seatContentionCounter.increment();
            }
            throw e;
        }
    }

    /**
     * 监控订单处理时间
     */
    @Around("execution(* com.flight.service.OrderService.createOrder(..))")
    @SuppressWarnings("checkstyle:IllegalThrows")
    public Object monitorOrderProcessing(ProceedingJoinPoint pjp) throws Throwable {
        long start = System.nanoTime();
        try {
            return pjp.proceed();
        } finally {
            long durationMs = (System.nanoTime() - start) / NANOS_PER_MILLI;
            orderProcessingTimer.record(durationMs, TimeUnit.MILLISECONDS);
            log.info("Order processing took {} ms", durationMs);
        }
    }
}