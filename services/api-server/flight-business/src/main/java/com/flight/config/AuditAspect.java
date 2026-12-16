package com.flight.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flight.dto.response.Result;
import com.flight.entity.AuditLog;
import com.flight.entity.User;
import com.flight.mapper.AuditLogMapper;
import com.flight.mapper.UserMapper;
import com.flight.util.PiiMasker;
import com.flight.util.SecurityUtil;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.AfterThrowing;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@Aspect
@Component
@Slf4j
@RequiredArgsConstructor
public class AuditAspect {

    private final AuditLogMapper auditLogMapper;
    private final UserMapper userMapper;
    private final ObjectMapper objectMapper;

    /**
     * 导出类端点的方法名 → 审计 target_type。
     *
     * <p>只登记目标类型，action 统一为 {@code EXPORT_<target>}，导出的具体方法名写进 detail。
     * 未登记的方法仍然会被 {@link #adminExports()} 切到，落到 {@code ADMIN}，因此**新增导出端点
     * 默认就有留痕** —— 这正是此前 9 个导出端点全部无审计的根因：每加一个端点都要手工补
     * pointcut + handler，漏掉就静默失去留痕。</p>
     */
    private static final Map<String, String> EXPORT_TARGET_TYPES = Map.ofEntries(
            Map.entry("exportMissingRoutes", "FLIGHT"),
            Map.entry("exportOrderDetail", "ORDER"),
            Map.entry("exportOrdersFiltered", "ORDER"),
            Map.entry("batchExportOrders", "ORDER"),
            Map.entry("exportOrders", "ORDER"),
            Map.entry("exportFlights", "FLIGHT"),
            Map.entry("exportOrdersS3", "ORDER"),
            Map.entry("exportFlightsS3", "FLIGHT"),
            Map.entry("exportAuditLogs", "AUDIT_LOG"),
            Map.entry("exportUsers", "USER"),
            Map.entry("exportMonthlyReport", "REPORT"));

    /** 未登记导出端点的兜底 target_type。 */
    private static final String DEFAULT_EXPORT_TARGET = "ADMIN";

    /** 审计失败原因最大长度，超出截断以避免日志膨胀。 */
    private static final int MAX_FAIL_REASON_LENGTH = 500;
    private static final int MAX_JSON_LENGTH = 2000;
    private static final int TRUNCATED_JSON_LENGTH = 1997;

    @Pointcut("execution(* com.flight.controller.AdminController.createFlight(..))")
    public void adminCreateFlight() {
    }

    @Pointcut("execution(* com.flight.controller.AdminController.updateFlight(..))")
    public void adminUpdateFlight() {
    }

    @Pointcut("execution(* com.flight.controller.AdminController.deleteFlight(..))")
    public void adminDeleteFlight() {
    }

    @Pointcut("execution(* com.flight.controller.AdminController.updateFlightStatus(..))")
    public void adminUpdateFlightStatus() {
    }

    /**
     * 全部导出类端点（按方法名前缀匹配，而非逐个枚举）。
     *
     * <p>导出是把 PII 批量带出系统的主要出口：{@code exportUsers} 含手机号/邮箱/累计消费，
     * {@code exportOrdersFiltered} 含解密后的乘客姓名与联系人手机号。此前这类端点 100% 无审计，
     * 管理员（或被窃取的管理员会话）可批量导出全站 PII 而不留任何痕迹。</p>
     */
    @Pointcut("execution(* com.flight.controller.AdminController.export*(..))")
    public void adminExports() {
    }

    @Pointcut("execution(* com.flight.controller.OrderController.create(..))")
    public void orderCreate() {
    }

    @Pointcut("execution(* com.flight.controller.OrderController.pay(..))")
    public void orderPay() {
    }

    @Pointcut("execution(* com.flight.controller.OrderController.refund(..))")
    public void orderRefund() {
    }

    @Pointcut("execution(* com.flight.controller.OrderController.change(..))")
    public void orderChange() {
    }

    @Pointcut("execution(* com.flight.controller.UserController.updateProfile(..))")
    public void userUpdateProfile() {
    }

    @Pointcut("execution(* com.flight.controller.UserController.changePassword(..))")
    public void userChangePassword() {
    }

    @Pointcut("execution(* com.flight.controller.MqMonitorController.retryDlq(..))")
    public void mqRetryDlq() {
    }

    @Pointcut("execution(* com.flight.controller.AuthController.login(..))")
    public void authLogin() {
    }

    @Pointcut("execution(* com.flight.controller.AuthController.register(..))")
    public void authRegister() {
    }

    /**
     * SubTask 9.4: 组合 pointcut，覆盖所有需要审计的 controller 写操作。
     * 用于 @AfterThrowing 切面捕获方法抛出的异常并记录失败审计日志。
     */
    @Pointcut("adminCreateFlight() || adminUpdateFlight() || adminDeleteFlight() || adminUpdateFlightStatus() "
            + "|| orderCreate() || orderPay() || orderRefund() || orderChange() "
            + "|| userUpdateProfile() || userChangePassword() || mqRetryDlq() "
            + "|| authLogin() || authRegister() || adminExports()")
    public void allAuditedOperations() {
    }

    /**
     * SubTask 9.4: 捕获 controller 方法抛出的异常，记录 FAILURE 审计日志。
     * <p>
     * 此切面在方法抛异常后触发（异常会继续向上抛给 GlobalExceptionHandler），
     * 记录操作类型、用户ID、IP、失败原因（异常类名+消息）、时间戳。
     * PII 字段沿用 {@link PiiMasker} 脱敏逻辑。
     * </p>
     */
    @AfterThrowing(pointcut = "allAuditedOperations()", throwing = "ex")
    public void logFailedOperation(JoinPoint joinPoint, Throwable ex) {
        try {
            String methodName = joinPoint.getSignature().getName();
            // 导出端点走同一套 action/target 解析，避免成功与失败两条路径写出不同的审计键值
            String exportTarget = EXPORT_TARGET_TYPES.getOrDefault(methodName, null);
            String action = exportTarget != null ? "EXPORT_" + exportTarget : mapMethodToAction(methodName);
            String targetType = exportTarget != null ? exportTarget
                    : mapMethodToTargetType(joinPoint.getSignature().getDeclaringType().getSimpleName());
            Long targetId = extractIdFromArgs(joinPoint);

            // 失败原因：异常类名 + 消息（截断防止超长）
            String failReason = ex.getClass().getSimpleName() + ": " + (ex.getMessage() != null ? ex.getMessage() : "");
            if (failReason.length() > MAX_FAIL_REASON_LENGTH) {
                failReason = failReason.substring(0, MAX_FAIL_REASON_LENGTH);
            }

            logAuditFailure(action, targetType, targetId,
                    "操作失败: " + failReason,
                    null, null);
        } catch (Exception logEx) {
            log.warn("Failed to log failure audit: {}", logEx.getMessage());
        }
    }

    /**
     * SubTask 9.4: 将 controller 方法名映射为审计 action 名称。
     */
    private String mapMethodToAction(String methodName) {
        return switch (methodName) {
            case "createFlight" -> "CREATE_FLIGHT";
            case "updateFlight" -> "UPDATE_FLIGHT";
            case "deleteFlight" -> "DELETE_FLIGHT";
            case "updateFlightStatus" -> "UPDATE_FLIGHT_STATUS";
            case "create" -> "CREATE_ORDER";
            case "pay" -> "PAY_ORDER";
            case "refund" -> "REFUND_ORDER";
            case "change" -> "CHANGE_ORDER";
            case "updateProfile" -> "UPDATE_PROFILE";
            case "changePassword" -> "CHANGE_PASSWORD";
            case "retryDlq" -> "RETRY_DLQ";
            case "login" -> "LOGIN";
            case "register" -> "REGISTER";
            default -> "OPERATION_" + methodName.toUpperCase(java.util.Locale.ROOT);
        };
    }

    /**
     * SubTask 9.4: 根据 controller 类名映射 targetType。
     */
    private String mapMethodToTargetType(String controllerSimpleName) {
        // 必须与读取方一致：AdminService 查询审计时用的是大写
        // （target_type = "USER" / "ORDER"）。此前这里写小写，导致切面记录的事件
        // 在用户审计面板、订单时间线里**一条都查不到** —— 写进去等于没写。
        return switch (controllerSimpleName) {
            case "AdminController" -> "FLIGHT";
            case "OrderController" -> "ORDER";
            case "UserController" -> "USER";
            case "MqMonitorController" -> "MQ_QUEUE";
            case "AuthController" -> "USER";
            default -> "UNKNOWN";
        };
    }

    /**
     * SubTask 9.4: 记录失败操作审计日志。
     * 复用 PII 脱敏逻辑，status=FAILURE。
     */
    private void logAuditFailure(String action, String targetType, Long targetId, String detail,
                                 String beforeValue, String afterValue) {
        try {
            AuditLog auditLog = new AuditLog();
            auditLog.setUserId(getCurrentUserIdOrNull());
            auditLog.setUsername(getCurrentUsername());
            auditLog.setAction(action);
            auditLog.setTargetType(targetType);
            auditLog.setTargetId(targetId);
            auditLog.setDetail(PiiMasker.maskAuditDetail(detail));
            auditLog.setBeforeValue(PiiMasker.maskAuditChange(beforeValue));
            auditLog.setAfterValue(PiiMasker.maskAuditChange(afterValue));
            auditLog.setStatus("FAILURE");
            auditLog.setIpAddress(getClientIp());
            auditLog.setCreatedAt(LocalDateTime.now());
            auditLogMapper.insert(auditLog);
        } catch (Exception e) {
            log.warn("Failed to log failure audit record: {}", e.getMessage());
        }
    }

    /**
     * SubTask 9.4: 检查 controller 方法返回的 Result 是否为业务失败（code != 200）。
     * 若是，则记录 FAILURE 审计日志（例如：状态机非法迁移、重复退款、参数校验失败等
     * 通过 Result.fail 返回而非抛异常的情况），并返回 true 表示已记录失败。
     *
     * @return true 表示结果是业务失败且已记录 FAILURE 审计；false 表示结果正常，调用方应继续记录 SUCCESS
     */
    private boolean logBusinessFailureIfResultIsError(JoinPoint joinPoint, Object result, String action, String targetType) {
        if (!(result instanceof Result<?> res)) {
            return false;
        }
        if (res.getCode() != HttpStatus.OK.value()) {
            String failReason = "业务失败 code=" + res.getCode()
                    + (res.getMessage() != null ? ", message=" + res.getMessage() : "");
            logAuditFailure(action, targetType, extractIdFromArgs(joinPoint), failReason, null, null);
            return true;
        }
        return false;
    }

    @AfterReturning(pointcut = "adminCreateFlight()", returning = "result")
    public void logAdminCreateFlight(JoinPoint joinPoint, Object result) {
        if (logBusinessFailureIfResultIsError(joinPoint, result, "CREATE_FLIGHT", "flight")) {
            return;
        }
        logAudit("CREATE_FLIGHT", "FLIGHT", extractIdFromArgs(joinPoint), "AdminController.createFlight", null, serializeArgs(joinPoint));
    }

    @AfterReturning(pointcut = "adminUpdateFlight()", returning = "result")
    public void logAdminUpdateFlight(JoinPoint joinPoint, Object result) {
        if (logBusinessFailureIfResultIsError(joinPoint, result, "UPDATE_FLIGHT", "flight")) {
            return;
        }
        logAudit("UPDATE_FLIGHT", "FLIGHT", extractIdFromArgs(joinPoint), "AdminController.updateFlight", null, serializeArgs(joinPoint));
    }

    @AfterReturning(pointcut = "adminDeleteFlight()", returning = "result")
    public void logAdminDeleteFlight(JoinPoint joinPoint, Object result) {
        if (logBusinessFailureIfResultIsError(joinPoint, result, "DELETE_FLIGHT", "flight")) {
            return;
        }
        logAudit("DELETE_FLIGHT", "FLIGHT", extractIdFromArgs(joinPoint), "AdminController.deleteFlight", null, null);
    }

    @AfterReturning(pointcut = "adminUpdateFlightStatus()", returning = "result")
    public void logAdminUpdateFlightStatus(JoinPoint joinPoint, Object result) {
        if (logBusinessFailureIfResultIsError(joinPoint, result, "UPDATE_FLIGHT_STATUS", "flight")) {
            return;
        }
        logAudit("UPDATE_FLIGHT_STATUS", "FLIGHT", extractIdFromArgs(joinPoint),
                "AdminController.updateFlightStatus", null, serializeArgs(joinPoint));
    }

    /**
     * 记录导出类端点的审计日志。
     *
     * <p>请求参数不写入 afterValue：导出参数里常含手机号等 PII，审计表不应成为第二份 PII 副本。
     * detail 只记录调用的方法名，保留「谁在何时导出了哪类数据」这一关键事实。</p>
     */
    @AfterReturning(pointcut = "adminExports()", returning = "result")
    public void logAdminExport(JoinPoint joinPoint, Object result) {
        String methodName = joinPoint.getSignature().getName();
        String targetType = EXPORT_TARGET_TYPES.getOrDefault(methodName, DEFAULT_EXPORT_TARGET);
        String action = "EXPORT_" + targetType;
        if (logBusinessFailureIfResultIsError(joinPoint, result, action, targetType)) {
            return;
        }
        logAudit(action, targetType, extractIdFromArgs(joinPoint),
                "AdminController." + methodName, null, null);
    }

    @AfterReturning(pointcut = "orderCreate()", returning = "result")
    public void logOrderCreate(JoinPoint joinPoint, Object result) {
        if (logBusinessFailureIfResultIsError(joinPoint, result, "CREATE_ORDER", "order")) {
            return;
        }
        logAudit("CREATE_ORDER", "order", extractOrderIdFromResult(result), "OrderController.create", null, serializeArgs(joinPoint));
    }

    @AfterReturning(pointcut = "orderPay()", returning = "result")
    public void logOrderPay(JoinPoint joinPoint, Object result) {
        if (logBusinessFailureIfResultIsError(joinPoint, result, "PAY_ORDER", "order")) {
            return;
        }
        logAudit("PAY_ORDER", "order", extractIdFromArgs(joinPoint), "OrderController.pay", null, null);
    }

    @AfterReturning(pointcut = "orderRefund()", returning = "result")
    public void logOrderRefund(JoinPoint joinPoint, Object result) {
        if (logBusinessFailureIfResultIsError(joinPoint, result, "REFUND_ORDER", "order")) {
            return;
        }
        logAudit("REFUND_ORDER", "order", extractIdFromArgs(joinPoint), "OrderController.refund", null, null);
    }

    @AfterReturning(pointcut = "orderChange()", returning = "result")
    public void logOrderChange(JoinPoint joinPoint, Object result) {
        if (logBusinessFailureIfResultIsError(joinPoint, result, "CHANGE_ORDER", "order")) {
            return;
        }
        logAudit("CHANGE_ORDER", "order", extractIdFromArgs(joinPoint), "OrderController.change", null, serializeArgs(joinPoint));
    }

    @AfterReturning(pointcut = "userUpdateProfile()", returning = "result")
    public void logUserUpdateProfile(JoinPoint joinPoint, Object result) {
        Long userId = getCurrentUserIdOrNull();
        if (logBusinessFailureIfResultIsError(joinPoint, result, "UPDATE_PROFILE", "user")) {
            return;
        }
        logAudit("UPDATE_PROFILE", "user", userId, "UserController.updateProfile", null, serializeArgs(joinPoint));
    }

    @AfterReturning(pointcut = "userChangePassword()", returning = "result")
    public void logUserChangePassword(JoinPoint joinPoint, Object result) {
        Long userId = getCurrentUserIdOrNull();
        if (logBusinessFailureIfResultIsError(joinPoint, result, "CHANGE_PASSWORD", "user")) {
            return;
        }
        logAudit("CHANGE_PASSWORD", "user", userId, "UserController.changePassword", null, null);
    }

    @AfterReturning(pointcut = "mqRetryDlq()", returning = "result")
    public void logMqRetryDlq(JoinPoint joinPoint, Object result) {
        String queueName = extractStringArg(joinPoint, 0);
        Long targetId = queueName != null ? (long) queueName.hashCode() : null;
        logAudit("RETRY_DLQ", "mq_queue", targetId, "MqMonitorController.retryDlq", null, serializeArgs(joinPoint));
    }

    @AfterReturning(pointcut = "authLogin()", returning = "result")
    public void logAuthLogin(JoinPoint joinPoint, Object result) {
        Long userId = getUserIdFromLoginResult(result);
        logAudit("LOGIN", "user", userId, "AuthController.login", null, serializeArgs(joinPoint));
    }

    @AfterReturning(pointcut = "authRegister()", returning = "result")
    public void logAuthRegister(JoinPoint joinPoint, Object result) {
        Long userId = getUserIdFromRegisterResult(result);
        logAudit("REGISTER", "user", userId, "AuthController.register", null, serializeArgs(joinPoint));
    }

    @Around("execution(* com.flight.controller.SystemController.*(..))")
    public Object logSystemOperations(ProceedingJoinPoint joinPoint) throws Exception {
        String methodName = joinPoint.getSignature().getName();
        String action = mapSystemAction(methodName);
        Object result;
        try {
            result = joinPoint.proceed();
        } catch (Exception e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
        logAudit(action, "system", null, "SystemController." + methodName, null, serializeArgs(joinPoint));
        return result;
    }

    private String mapSystemAction(String methodName) {
        return switch (methodName) {
            case "clearCache" -> "CLEAR_CACHE";
            case "reloadConfig" -> "RELOAD_CONFIG";
            case "exportData" -> "EXPORT_DATA";
            default -> "SYSTEM_OPERATION";
        };
    }

    private void logAudit(String action, String targetType, Long targetId, String detail,
                          String beforeValue, String afterValue) {
        try {
            AuditLog auditLog = new AuditLog();
            auditLog.setUserId(getCurrentUserIdOrNull());
            auditLog.setUsername(getCurrentUsername());
            auditLog.setAction(action);
            auditLog.setTargetType(targetType);
            auditLog.setTargetId(targetId);
            // Apply PII masking to detail field
            auditLog.setDetail(PiiMasker.maskAuditDetail(detail));
            // Apply PII masking to before/after values
            auditLog.setBeforeValue(PiiMasker.maskAuditChange(beforeValue));
            auditLog.setAfterValue(PiiMasker.maskAuditChange(afterValue));
            auditLog.setStatus("SUCCESS");
            auditLog.setIpAddress(getClientIp());
            auditLog.setCreatedAt(LocalDateTime.now());
            auditLogMapper.insert(auditLog);
        } catch (Exception e) {
            log.warn("Failed to log audit: {}", e.getMessage());
        }
    }

    private Long getCurrentUserIdOrNull() {
        try {
            return SecurityUtil.getCurrentUserId();
        } catch (Exception e) {
            return null;
        }
    }

    private String getCurrentUsername() {
        try {
            Long userId = SecurityUtil.getCurrentUserId();
            if (userId != null) {
                User user = userMapper.selectById(userId);
                if (user != null) {
                    return user.getUsername();
                }
            }
        } catch (Exception e) {
            log.debug("Unable to resolve current username for audit logging: {}", e.getMessage());
        }
        return null;
    }

    private Long extractIdFromArgs(JoinPoint joinPoint) {
        Object[] args = joinPoint.getArgs();
        if (args.length > 0 && args[0] instanceof Long) {
            return (Long) args[0];
        }
        return null;
    }

    private String extractStringArg(JoinPoint joinPoint, int index) {
        Object[] args = joinPoint.getArgs();
        if (args.length > index && args[index] instanceof String) {
            return (String) args[index];
        }
        return null;
    }

    private Long extractOrderIdFromResult(Object result) {
        if (result == null) {
            return null;
        }
        try {
            var resultClass = result.getClass();
            var dataField = resultClass.getDeclaredField("data");
            dataField.setAccessible(true);
            Object data = dataField.get(result);
            if (data != null) {
                var dataClass = data.getClass();
                // OrderVO uses "id" field (not "orderId")
                var orderIdField = dataClass.getDeclaredField("id");
                if (orderIdField != null) {
                    orderIdField.setAccessible(true);
                    Object orderId = orderIdField.get(data);
                    if (orderId instanceof Long) {
                        return (Long) orderId;
                    }
                }
            }
        } catch (RuntimeException | ReflectiveOperationException e) {
            log.debug("Failed to extract orderId from result: {}", e.getMessage());
        }
        return null;
    }

    private Long getUserIdFromLoginResult(Object result) {
        return extractUserIdFromResult(result);
    }

    private Long getUserIdFromRegisterResult(Object result) {
        return extractUserIdFromResult(result);
    }

    private Long extractUserIdFromResult(Object result) {
        if (result == null) {
            return null;
        }
        try {
            var resultClass = result.getClass();
            var dataField = resultClass.getDeclaredField("data");
            dataField.setAccessible(true);
            Object data = dataField.get(result);
            if (data != null) {
                var dataClass = data.getClass();
                var userIdField = dataClass.getDeclaredField("userId");
                if (userIdField != null) {
                    userIdField.setAccessible(true);
                    Object userId = userIdField.get(data);
                    if (userId instanceof Long) {
                        return (Long) userId;
                    }
                }
            }
        } catch (RuntimeException | ReflectiveOperationException e) {
            log.debug("Failed to extract userId from result: {}", e.getMessage());
        }
        return null;
    }

    private String serializeArgs(JoinPoint joinPoint) {
        try {
            Object[] args = joinPoint.getArgs();
            Map<String, Object> argsMap = new LinkedHashMap<>();
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg != null) {
                    Class<?> clazz = arg.getClass();
                    if (clazz.isPrimitive() || clazz.getName().startsWith("java.lang.")
                            || clazz.getName().startsWith("java.util.")) {
                        // Apply PII masking to string arguments
                        if (arg instanceof String) {
                            argsMap.put("arg" + i, PiiMasker.mask((String) arg));
                        } else {
                            argsMap.put("arg" + i, arg);
                        }
                    } else {
                        argsMap.put("arg" + i, clazz.getSimpleName());
                    }
                }
            }
            String json = objectMapper.writeValueAsString(argsMap);
            // Apply additional PII masking to the JSON output
            json = PiiMasker.mask(json);
            if (json.length() > MAX_JSON_LENGTH) {
                return json.substring(0, TRUNCATED_JSON_LENGTH) + "...";
            }
            return json;
        } catch (Exception e) {
            log.debug("Failed to serialize args: {}", e.getMessage());
            return null;
        }
    }

    private String getClientIp() {
        try {
            HttpServletRequest request =
                    ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
            String ip = request.getHeader("X-Forwarded-For");
            if (ip == null || ip.isBlank()) {
                ip = request.getHeader("X-Real-IP");
            }
            if (ip == null || ip.isBlank()) {
                ip = request.getRemoteAddr();
            }
            if (ip != null && ip.contains(",")) {
                ip = ip.split(",")[0].trim();
            }
            return ip;
        } catch (RuntimeException e) {
            return "unknown";
        }
    }
}