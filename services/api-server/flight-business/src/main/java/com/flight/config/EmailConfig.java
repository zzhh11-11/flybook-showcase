package com.flight.config;

import com.flight.entity.EmailFailure;
import com.flight.mapper.EmailFailureMapper;
import com.flight.service.EmailService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

/**
 * Email infrastructure configuration.
 * <p>
 * Wraps the active {@link EmailService} implementation with retry logic and failure recording.
 * All email sends are dispatched asynchronously so HTTP responses are never blocked.
 * <p>
 * Retry strategy: 3 attempts with exponential backoff (1s, 4s, 9s).
 * Final failures are persisted to the {@code email_failures} table.
 */
@Configuration
@Slf4j
public class EmailConfig {

    private static final int MAX_RETRIES = 3;
    private static final long[] BACKOFF_DELAYS_MS = {1000L, 4000L, 9000L};
    private static final int EMAIL_MAX_POOL_SIZE = 5;
    private static final int EMAIL_QUEUE_CAPACITY = 200;
    private static final int EMAIL_AWAIT_TERMINATION_SECONDS = 10;

    @Bean(name = "emailTaskExecutor")
    public Executor emailTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(EMAIL_MAX_POOL_SIZE);
        executor.setQueueCapacity(EMAIL_QUEUE_CAPACITY);
        executor.setThreadNamePrefix("email-send-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(EMAIL_AWAIT_TERMINATION_SECONDS);
        executor.initialize();
        return executor;
    }

    @Bean
    @Primary
    public EmailService retryableEmailService(
            EmailService delegate,
            EmailFailureMapper failureMapper,
            @Qualifier("emailTaskExecutor") Executor emailExecutor) {
        return new RetryableEmailServiceProxy(delegate, failureMapper, emailExecutor);
    }

    /**
     * Proxy that wraps an EmailService implementation with retry, async dispatch, and failure recording.
     */
    static class RetryableEmailServiceProxy implements EmailService {

        private static final int MAX_SUBJECT_LENGTH = 500;

        private final EmailService delegate;
        private final EmailFailureMapper failureMapper;
        private final Executor executor;

        RetryableEmailServiceProxy(EmailService delegate, EmailFailureMapper failureMapper, Executor executor) {
            this.delegate = delegate;
            this.failureMapper = failureMapper;
            this.executor = executor;
        }

        @Override
        public boolean sendSimpleMail(String to, String subject, String content) {
            return dispatchAsync(() -> delegate.sendSimpleMail(to, subject, content),
                    to, subject, content);
        }

        @Override
        public boolean sendHtmlMail(String to, String subject, String htmlContent) {
            return dispatchAsync(() -> delegate.sendHtmlMail(to, subject, htmlContent),
                    to, subject, htmlContent);
        }

        @Override
        public boolean sendVerificationCode(String to, String code) {
            return dispatchAsync(() -> delegate.sendVerificationCode(to, code),
                    to, "Verification Code", code);
        }

        @Override
        public String getProviderName() {
            return delegate.getProviderName();
        }

        /**
         * Submit the send operation to the async executor without blocking the caller.
         * The actual send (with retries) runs on a background thread.
         *
         * @return true if the task was accepted by the executor, false if rejected
         */
        private boolean dispatchAsync(Supplier<Boolean> sendTask, String to, String subject, String content) {
            try {
                CompletableFuture.runAsync(() -> executeWithRetry(sendTask, to, subject, content), executor);
                return true;
            } catch (RejectedExecutionException e) {
                log.error("Email task rejected by executor for {}: {}", to, e.getMessage());
                recordFailure(to, subject, content, "Executor rejected: " + e.getMessage(), 0);
                return false;
            }
        }

        /**
         * Attempt the send with exponential backoff retries.
         * On final failure, write to email_failures.
         */
        private void executeWithRetry(Supplier<Boolean> sendTask, String to, String subject, String content) {
            Exception lastException = null;
            for (int attempt = 0; attempt < MAX_RETRIES; attempt++) {
                try {
                    boolean result = sendTask.get();
                    if (result) {
                        if (attempt > 0) {
                            log.info("Email sent successfully to {} on retry attempt {}/{}",
                                    to, attempt + 1, MAX_RETRIES);
                        }
                        return;
                    }
                } catch (Exception e) {
                    lastException = e;
                    log.error("Email attempt {}/{} failed for {}: subject={}, error={}",
                            attempt + 1, MAX_RETRIES, to, subject, e.getMessage());
                }

                if (attempt < MAX_RETRIES - 1) {
                    long delayMs = BACKOFF_DELAYS_MS[attempt];
                    log.warn("Retrying email to {} after {}ms (attempt {}/{})",
                            to, delayMs, attempt + 2, MAX_RETRIES);
                    try {
                        Thread.sleep(delayMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        log.warn("Email retry interrupted for {}", to);
                        recordFailure(to, subject, content,
                                "Retry interrupted: " + ie.getMessage(), attempt + 1);
                        return;
                    }
                }
            }

            String errorMsg = lastException != null ? lastException.getMessage() : "Unknown error";
            log.error("All {} retries exhausted for {}: {}", MAX_RETRIES, to, errorMsg);
            recordFailure(to, subject, content, errorMsg, MAX_RETRIES);
        }

        private void recordFailure(String to, String subject, String content,
                                    String errorMessage, int retryCount) {
            try {
                EmailFailure failure = new EmailFailure();
                failure.setRecipient(to);
                failure.setSubject(subject != null && subject.length() > MAX_SUBJECT_LENGTH
                        ? subject.substring(0, MAX_SUBJECT_LENGTH) : subject);
                failure.setContent(content != null && content.length() > 1000
                        ? content.substring(0, 1000) : content);
                failure.setProvider(delegate.getProviderName());
                failure.setErrorMessage(
                        errorMessage != null && errorMessage.length() > 1000
                                ? errorMessage.substring(0, 1000) : errorMessage);
                failure.setRetryCount(retryCount);
                failure.setStatus("FAILED");
                failure.setCreatedAt(LocalDateTime.now());
                failure.setLastRetryAt(LocalDateTime.now());
                failureMapper.insert(failure);
                log.info("Email failure recorded: id={}, recipient={}, provider={}",
                        failure.getId(), to, delegate.getProviderName());
            } catch (Exception e) {
                log.error("Failed to record email failure for {}: {}", to, e.getMessage(), e);
            }
        }
    }
}
