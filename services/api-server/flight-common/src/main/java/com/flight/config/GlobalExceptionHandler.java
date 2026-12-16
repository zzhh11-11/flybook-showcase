package com.flight.config;

import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.flight.dto.response.Result;
import com.flight.exception.BadRequestException;
import com.flight.exception.ErrorCode;
import com.flight.exception.FlightDeletionConflictException;
import com.flight.exception.ForbiddenException;
import com.flight.exception.OptimisticLockException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.exception.SeatConflictException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.NoHandlerFoundException;

import java.time.DateTimeException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    private static final int HTTP_STATUS_CONFLICT = 409;
    private static final int HTTP_STATUS_METHOD_NOT_ALLOWED = 405;
    private static final int HTTP_STATUS_UNSUPPORTED_MEDIA_TYPE = 415;
    private static final int MAX_MESSAGE_LENGTH = 200;

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<Map<String, String>> handleValidation(MethodArgumentNotValidException e) {
        Map<String, String> errors = new LinkedHashMap<>();
        e.getBindingResult().getFieldErrors().forEach(fe ->
                errors.put(fe.getField(), fe.getDefaultMessage()));
        String msg = errors.values().stream()
                .filter(m -> m != null && !m.isBlank())
                .collect(Collectors.joining("; "));
        if (msg.isBlank()) {
            msg = "参数校验失败";
        }
        log.warn("Bean validation failed: {}", msg);
        return Result.fail(ErrorCode.BAD_REQUEST.getCode(), msg, errors);
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(ConstraintViolationException.class)
    public Result<Void> handleConstraintViolation(ConstraintViolationException e) {
        String msg = e.getConstraintViolations().stream()
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.joining("; "));
        log.warn("Constraint violation: {}", msg);
        return Result.fail(ErrorCode.BAD_REQUEST.getCode(), msg);
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<Void> handleBadJson(HttpMessageNotReadableException e) {
        String msg = "请求数据格式错误";
        if (e.getCause() instanceof InvalidFormatException ife) {
            msg = "参数格式不正确: " + ife.getTargetType().getSimpleName();
        }
        return Result.fail(ErrorCode.BAD_REQUEST.getCode(), msg);
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    @ExceptionHandler(ResourceNotFoundException.class)
    public Result<Void> handleResourceNotFound(ResourceNotFoundException e) {
        return Result.fail(ErrorCode.NOT_FOUND.getCode(), e.getMessage());
    }

    @ResponseStatus(HttpStatus.FORBIDDEN)
    @ExceptionHandler(ForbiddenException.class)
    public Result<Void> handleForbidden(ForbiddenException e) {
        return Result.fail(ErrorCode.FORBIDDEN.getCode(), e.getMessage());
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(BadRequestException.class)
    public Result<Void> handleBadRequest(BadRequestException e) {
        log.warn("Bad request: {}", e.getMessage());
        return Result.fail(ErrorCode.BAD_REQUEST.getCode(), e.getMessage());
    }

    /**
     * Optimistic lock version conflict — the entity was modified by another
     * concurrent transaction. Tell the user to refresh and retry.
     */
    @ResponseStatus(HttpStatus.CONFLICT)
    @ExceptionHandler(OptimisticLockException.class)
    public Result<Void> handleOptimisticLock(OptimisticLockException e) {
        log.warn("Optimistic lock conflict: {}", e.getMessage());
        return Result.fail(HTTP_STATUS_CONFLICT,
                e.getMessage() != null ? e.getMessage() : "数据已被其他操作修改，请刷新后重试");
    }

    /**
     * 航班删除冲突 —— 存在活跃订单或已售座位时拒绝删除。
     * <p>
     * 返回 HTTP 409，body 中 data 字段携带 {@code conflictType} 与 {@code count}，
     * 供前端展示冲突明细并禁用删除按钮。
     * </p>
     */
    @ResponseStatus(HttpStatus.CONFLICT)
    @ExceptionHandler(FlightDeletionConflictException.class)
    public Result<Map<String, Object>> handleFlightDeletionConflict(FlightDeletionConflictException e) {
        log.warn("Flight deletion conflict: type={}, count={}", e.getConflictType(), e.getCount());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("conflictType", e.getConflictType());
        data.put("count", e.getCount());
        return new Result<>(HTTP_STATUS_CONFLICT,
                "航班删除冲突: " + e.getConflictType(), data);
    }

    /**
     * 座位冲突 —— 取消订单预校验时发现座位已被其他订单占用。
     * 返回 HTTP 409，body 中 data 字段携带 conflictType 与 currentOrderId。
     */
    @ResponseStatus(HttpStatus.CONFLICT)
    @ExceptionHandler(SeatConflictException.class)
    public Result<Map<String, Object>> handleSeatConflict(SeatConflictException e) {
        log.warn("Seat conflict: currentOrderId={}", e.getCurrentOrderId());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("conflictType", e.getConflictType());
        data.put("currentOrderId", e.getCurrentOrderId());
        return new Result<>(HTTP_STATUS_CONFLICT, e.getMessage(), data);
    }

    @ResponseStatus(HttpStatus.FORBIDDEN)
    @ExceptionHandler(AccessDeniedException.class)
    public Result<Void> handleAccessDenied(AccessDeniedException e) {
        return Result.fail(ErrorCode.FORBIDDEN.getCode(), "权限不足");
    }

    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    @ExceptionHandler(DataAccessException.class)
    public Result<Void> handleDataAccess(DataAccessException e) {
        log.error("数据库操作异常", e);
        return Result.fail(ErrorCode.INTERNAL_ERROR.getCode(), "数据库操作异常");
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(IllegalArgumentException.class)
    public Result<Void> handleIllegalArgument(IllegalArgumentException e) {
        log.warn("业务参数异常: {}", e.getMessage());
        // Only return the message if it appears to be a user-facing validation message,
        // not an internal stack trace or class name
        String msg = e.getMessage();
        if (msg != null && (msg.contains("Exception") || msg.contains("Caused by:")
                || msg.length() > MAX_MESSAGE_LENGTH)) {
            msg = "请求参数不合法";
        }
        return Result.fail(ErrorCode.BAD_REQUEST.getCode(), msg != null ? msg : "请求参数不合法");
    }

    /**
     * IllegalStateException — typically thrown when an operation is attempted
     * on an entity in a terminal state (e.g. re-auditing a REFUNDED order).
     * Returns HTTP 409 Conflict so the client knows the request conflicts
     * with the current resource state.
     */
    @ResponseStatus(HttpStatus.CONFLICT)
    @ExceptionHandler(IllegalStateException.class)
    public Result<Void> handleIllegalState(IllegalStateException e) {
        log.warn("状态机冲突: {}", e.getMessage());
        return Result.fail(HTTP_STATUS_CONFLICT,
                e.getMessage() != null ? e.getMessage() : "订单状态冲突，无法执行此操作");
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Result<Void> handleMissingParam(MissingServletRequestParameterException e) {
        return Result.fail(ErrorCode.BAD_REQUEST.getCode(), "缺少请求参数: " + e.getParameterName());
    }

    @ResponseStatus(HttpStatus.METHOD_NOT_ALLOWED)
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public Result<Void> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        return Result.fail(HTTP_STATUS_METHOD_NOT_ALLOWED, "不支持的请求方法: " + e.getMethod());
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    @ExceptionHandler(NoHandlerFoundException.class)
    public Result<Void> handleNoHandlerFound(NoHandlerFoundException e) {
        return Result.fail(ErrorCode.NOT_FOUND.getCode(), "请求路径不存在: " + e.getRequestURL());
    }

    /**
     * Handle path/query parameter type conversion failures, e.g. {@code GET /api/orders/abc}
     * where the path variable is declared as {@code Long}. Returns 400 Bad Request instead
     * of leaking a 500 to the client.
     */
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        String name = e.getName() != null ? e.getName() : "参数";
        Class<?> requiredType = e.getRequiredType();
        String required = requiredType != null ? requiredType.getSimpleName() : "未知";
        String msg = "参数 " + name + " 类型不正确，应为 " + required;
        return Result.fail(ErrorCode.BAD_REQUEST.getCode(), msg);
    }

    /**
     * Handle unsupported request body media types, e.g. sending {@code Content-Type: application/xml}
     * to an endpoint that only consumes JSON. Returns 415 Unsupported Media Type instead of 500.
     */
    @ResponseStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public Result<Void> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException e) {
        return Result.fail(HTTP_STATUS_UNSUPPORTED_MEDIA_TYPE,
                "不支持的媒体类型: " + e.getContentType());
    }

    /**
     * Handle {@link ResponseStatusException} thrown by controllers/services to signal
     * a specific HTTP status (e.g. idempotent duplicate submissions → 409 Conflict).
     * Must be declared before the generic {@code RuntimeException} handler so Spring
     * matches the more specific type. Otherwise it would fall through to
     * {@link #handleRuntime(RuntimeException)} and return 500.
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result<Void>> handleResponseStatusException(ResponseStatusException e) {
        HttpStatus status = (HttpStatus) e.getStatusCode();
        int code = status.value();
        String message = e.getReason() != null ? e.getReason() : status.getReasonPhrase();
        log.warn("ResponseStatusException: status={}, message={}", status, message);
        return ResponseEntity.status(status).body(Result.fail(code, message));
    }

    /**
     * 处理日期/时间解析失败（如 {@code date=2026-13-40}）。
     * {@code DateTimeException} 是 {@code DateTimeParseException} 的父类，
     * 若不单独捕获会落到 {@link #handleRuntime} 返回 500；这里映射为 400，
     * 语义上属于客户端参数错误。
     */
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(DateTimeException.class)
    public Result<Void> handleDateTime(DateTimeException e) {
        log.warn("日期或时间参数不合法: {}", e.getMessage());
        return Result.fail(ErrorCode.BAD_REQUEST.getCode(), "日期或时间格式不正确");
    }

    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    @ExceptionHandler(RuntimeException.class)
    public Result<Void> handleRuntime(RuntimeException e) {
        log.error("未预期的运行时异常", e);
        return Result.fail(ErrorCode.INTERNAL_ERROR.getCode(), "服务器内部错误");
    }

    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    @ExceptionHandler(Exception.class)
    public Result<Void> handleException(Exception e) {
        log.error("系统异常", e);
        return Result.fail(ErrorCode.INTERNAL_ERROR.getCode(), "服务器内部错误");
    }
}