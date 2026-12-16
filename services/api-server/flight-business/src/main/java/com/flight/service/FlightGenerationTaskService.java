package com.flight.service;

import com.flight.dto.response.FlightGenerationTaskVO;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Manages in-memory status and asynchronous execution of batch flight generation tasks.
 */
@Slf4j
@Service
public class FlightGenerationTaskService {

    private static final int MAX_ROUTES = 50;
    private static final int MAX_ERROR_MESSAGES = 10;
    private static final Pattern ROUTE_PATTERN = Pattern.compile("^[A-Za-z]{3}-[A-Za-z]{3}$");

    private final FlightDataService flightDataService;
    private final Executor executor;

    private final ConcurrentHashMap<String, FlightGenerationTaskVO> tasks = new ConcurrentHashMap<>();

    public FlightGenerationTaskService(FlightDataService flightDataService,
                                       @Qualifier("eventExecutor") Executor executor) {
        this.flightDataService = flightDataService;
        this.executor = executor;
    }

    /**
     * Submit a batch generation task and return its initial status immediately.
     * The actual generation runs asynchronously in the background.
     */
    public FlightGenerationTaskVO submitTask(List<String> routes, String date) {
        validateRequest(routes, date);

        String taskId = generateTaskId();
        FlightGenerationTaskVO task = FlightGenerationTaskVO.builder()
                .taskId(taskId)
                .status("PENDING")
                .total(routes.size())
                .processed(0)
                .succeeded(0)
                .failed(0)
                .createdAt(LocalDateTime.now())
                .errors(new ArrayList<>())
                .build();

        tasks.put(taskId, task);

        CompletableFuture.runAsync(() -> executeTask(task, routes, date), executor);

        return task;
    }

    /**
     * Retrieve the current status of a task by its ID.
     *
     * @throws ResourceNotFoundException if the task does not exist
     */
    public FlightGenerationTaskVO getTask(String taskId) {
        FlightGenerationTaskVO task = tasks.get(taskId);
        if (task == null) {
            throw new ResourceNotFoundException("任务");
        }
        return task;
    }

    /**
     * Cancel a running flight generation task. Idempotent for already-terminal tasks.
     * <p>
     * 已生成航班保留，未处理航线在 {@link #executeTask} 循环中通过 status 检查终止。
     * 与 {@code FlightCoverageFillTask.cancelTask} 行为对齐。
     * </p>
     *
     * @throws ResourceNotFoundException if the task does not exist
     */
    public FlightGenerationTaskVO cancelGenerateTask(String taskId) {
        FlightGenerationTaskVO task = tasks.get(taskId);
        if (task == null) {
            throw new ResourceNotFoundException("任务");
        }
        updateTask(task, t -> {
            if (isTerminalStatus(t.getStatus())) {
                return;
            }
            t.setStatus("CANCELLED");
            t.setCompletedAt(LocalDateTime.now());
            t.setRoute(null);
        });
        return task;
    }

    private boolean isTerminalStatus(String status) {
        return "COMPLETED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
    }

    private void executeTask(FlightGenerationTaskVO task, List<String> routes, String date) {
        updateTask(task, t -> t.setStatus("RUNNING"));

        for (String route : routes) {
            // 取消检查：若任务已被 cancel，提前退出循环，未处理航线终止
            if ("CANCELLED".equals(task.getStatus())) {
                log.info("Flight generation task {} cancelled, stopping at route {}", task.getTaskId(), route);
                return;
            }
            String normalizedRoute = route.trim().toUpperCase(Locale.ROOT);
            updateTask(task, t -> t.setRoute(normalizedRoute));

            String[] parts = normalizedRoute.split("-");
            try {
                flightDataService.searchFlights(date, parts[0], parts[1]);
                updateTask(task, t -> {
                    t.setProcessed(t.getProcessed() + 1);
                    t.setSucceeded(t.getSucceeded() + 1);
                });
            } catch (Exception e) {
                log.warn("Failed to generate flights for route {} on {}: {}", normalizedRoute, date, e.getMessage());
                updateTask(task, t -> {
                    t.setProcessed(t.getProcessed() + 1);
                    t.setFailed(t.getFailed() + 1);
                    addError(t, normalizedRoute + ": " + e.getMessage());
                });
            }
        }

        updateTask(task, t -> {
            // 若执行期间已被取消，则保持 CANCELLED 状态，不覆盖
            if ("CANCELLED".equals(t.getStatus())) {
                return;
            }
            t.setStatus(t.getFailed() == t.getTotal() ? "FAILED" : "COMPLETED");
            t.setCompletedAt(LocalDateTime.now());
            t.setRoute(null);
        });
    }

    private void validateRequest(List<String> routes, String date) {
        if (routes == null || routes.isEmpty()) {
            throw new BadRequestException("routes 不能为空");
        }
        if (routes.size() > MAX_ROUTES) {
            throw new BadRequestException("routes 最多 " + MAX_ROUTES + " 条");
        }
        if (date == null || date.isBlank()) {
            throw new BadRequestException("date 不能为空");
        }
        try {
            LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new BadRequestException("date 格式不正确，应为 yyyy-MM-dd");
        }
        for (String route : routes) {
            if (route == null || !ROUTE_PATTERN.matcher(route.trim()).matches()) {
                throw new BadRequestException("route 格式不正确: " + route);
            }
        }
    }

    private String generateTaskId() {
        return "fg-" + UUID.randomUUID().toString().replace("-", "");
    }

    private void addError(FlightGenerationTaskVO task, String message) {
        List<String> errors = task.getErrors();
        if (errors == null) {
            errors = new ArrayList<>();
            task.setErrors(errors);
        }
        if (errors.size() < MAX_ERROR_MESSAGES) {
            errors.add(message);
        }
    }

    private void updateTask(FlightGenerationTaskVO task, Consumer<FlightGenerationTaskVO> updater) {
        synchronized (task) {
            updater.accept(task);
        }
    }
}