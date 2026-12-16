package com.flight.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

@Configuration
@EnableAsync
public class AsyncConfig {

    /**
     * Generic event executor shared by: email send, order event bridging,
     * cache eviction, ES index init, simulated payment callback, refund/waitlist notify.
     *
     * Sizing rationale: these tasks are mostly I/O-bound (DB, Redis, SMTP, RabbitMQ).
     * Conservative rule of thumb: pool size ~= 2 * CPU cores for I/O-bound work.
     * CallerRunsPolicy ensures back-pressure instead of silently dropping tasks.
     */
    @Value("${app.async.core-size:8}")
    private int corePoolSize;

    @Value("${app.async.max-size:32}")
    private int maxPoolSize;

    @Value("${app.async.queue-capacity:200}")
    private int queueCapacity;

    private static final int AWAIT_TERMINATION_SECONDS = 30;

    @Bean("eventExecutor")
    public Executor eventExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("event-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(AWAIT_TERMINATION_SECONDS);
        // Back-pressure: when pool+queue are full, caller thread runs the task
        // instead of throwing RejectedExecutionException. This is safer than
        // AbortPolicy (default) for shared executors handling mixed workloads.
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }
}
