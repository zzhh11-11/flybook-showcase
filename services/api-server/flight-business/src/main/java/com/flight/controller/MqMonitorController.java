package com.flight.controller;

import com.flight.dto.response.Result;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * MQ (RabbitMQ) monitoring and management endpoints.
 * <p>
 * Proxies the RabbitMQ Management HTTP API to provide queue overview,
 * message preview, dead-letter management with per-message retry,
 * and health checks through the admin panel.
 * <p>
 * All endpoints require ADMIN role.
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/mq")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class MqMonitorController {

    /** 队列详情页默认预览消息条数。 */
    private static final int QUEUE_DETAIL_SAMPLE_COUNT = 5;
    /** 队列消息数达到该值即告警（warning）。 */
    private static final long WARNING_MESSAGE_THRESHOLD = 50L;
    private static final int HTTP_BAD_REQUEST = 400;
    private static final int HTTP_NOT_FOUND = 404;
    private static final int HTTP_SERVICE_UNAVAILABLE = 503;
    private static final int PEEK_SAMPLE_LIMIT = 20;
    private static final int RETRY_BATCH_MAX = 100;
    private static final int TRUNCATE_PAYLOAD_LIMIT = 500;

    /** 队列状态计数桶的下标：0=healthy、1=warning、2=critical。 */
    private static final int STATUS_BUCKETS = 3;
    private static final int STATUS_HEALTHY = 0;
    private static final int STATUS_WARNING = 1;
    private static final int STATUS_CRITICAL = 2;

    private final RestTemplate restTemplate;

    @Value("${rabbitmq.management.base-url:http://rabbitmq:15672}")
    private String rabbitmqMgmtBaseUrl;

    @Value("${rabbitmq.management.username:guest}")
    private String rabbitmqUsername;

    @Value("${rabbitmq.management.password:guest}")
    private String rabbitmqPassword;

    @Autowired
    private Environment environment;

    @PostConstruct
    public void validateCredentials() {
        // Fail fast on the well-known RabbitMQ default guest/guest outside dev,
        // so the management API is never reachable with public credentials.
        boolean dev = Arrays.asList(environment.getActiveProfiles()).contains("dev");
        if ("guest".equals(rabbitmqUsername) && "guest".equals(rabbitmqPassword)) {
            if (dev) {
                log.warn("RabbitMQ management credentials use the well-known default 'guest/guest'. "
                        + "Override rabbitmq.management.username/password for production deployments.");
            } else {
                throw new IllegalStateException(
                        "RabbitMQ management credentials are the well-known default 'guest/guest'. "
                        + "Override rabbitmq.management.username/password (or env) in any non-dev environment.");
            }
        }
    }

    private static final String DEFAULT_VHOST = "%2F";
    private static final java.util.regex.Pattern SAFE_QUEUE_NAME =
            java.util.regex.Pattern.compile("^[a-zA-Z0-9._-]+$");

    /** RabbitMQ internal/system queues — filtered from overview. */
    private static final Set<String> SYSTEM_QUEUE_PREFIXES = Set.of(
            "amq.", "spring.", "tmp."
    );

    // ── Validation ─────────────────────────────────────────────────────────

    private String validateQueueName(String name) {
        if (name == null || name.isBlank() || !SAFE_QUEUE_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("无效的队列名称: " + name);
        }
        return name;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Public Endpoints
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Dynamic queue overview — discovers ALL application queues from RabbitMQ.
     * System queues (amq.*, spring.*, tmp.*) are filtered out.
     */
    @GetMapping("/overview")
    public Result<Map<String, Object>> getOverview() {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> allQueues = fetchFromRabbitMQ("/api/queues", List.class);
        if (allQueues == null) {
            return Result.fail(HTTP_SERVICE_UNAVAILABLE, "无法连接 RabbitMQ Management API");
        }

        // Filter to application queues only
        List<Map<String, Object>> appQueues = allQueues.stream()
                .filter(q -> {
                    String name = Objects.toString(q.get("name"), "");
                    return !name.isBlank() && SYSTEM_QUEUE_PREFIXES.stream().noneMatch(name::startsWith);
                })
                .toList();

        List<Map<String, Object>> queues = new ArrayList<>();
        long totalMessages = 0;
        int totalConsumers = 0;
        int[] statusCounter = new int[STATUS_BUCKETS];

        // Separate regular queues and DLQs for cross-referencing
        List<Map<String, Object>> regularList = new ArrayList<>();
        List<Map<String, Object>> dlqList = new ArrayList<>();
        for (Map<String, Object> q : appQueues) {
            String name = Objects.toString(q.get("name"), "");
            if (name.endsWith(".dlq")) {
                dlqList.add(q);
            } else {
                regularList.add(q);
            }
        }

        // Build DLQ lookup: dlqName -> messages count
        Map<String, Long> dlqMsgCount = new LinkedHashMap<>();
        for (Map<String, Object> dq : dlqList) {
            String name = Objects.toString(dq.get("name"), "");
            dlqMsgCount.put(name, getLong(dq, "messages", 0));
        }

        for (Map<String, Object> q : regularList) {
            Map<String, Object> summary = buildQueueSummary(q, allQueues);
            queues.add(summary);
            countStatus(summary, statusCounter);
            totalMessages += getLong(summary, "messages", 0);
            totalConsumers += getInt(summary, "consumers", 0);
        }

        // Add orphan DLQs (no corresponding regular queue found)
        for (Map<String, Object> dq : dlqList) {
            String dlqName = Objects.toString(dq.get("name"), "");
            String baseName = dlqName.replace(".dlq", ".queue");
            boolean hasRegular = regularList.stream()
                    .anyMatch(r -> baseName.equals(Objects.toString(r.get("name"), "")));
            if (!hasRegular) {
                Map<String, Object> summary = buildQueueSummary(dq, allQueues);
                summary.put("isOrphanDlq", true);
                queues.add(summary);
                // 孤儿 DLQ 也必须计入健康统计：它已经出现在 queues 列表里（运维看得到那一行），
                // 如果统计数字跳过它，就会出现「列表里有条红色的队列，但 warningCount 是 0」——
                // 顶部汇总与明细自相矛盾，运维只能靠自己一行行数。
                countStatus(summary, statusCounter);
                totalMessages += getLong(summary, "messages", 0);
                totalConsumers += getInt(summary, "consumers", 0);
            }
        }

        // Compute totalDlqMessages from DLQ lookup
        long totalDlqMessages = dlqMsgCount.values().stream().mapToLong(Long::longValue).sum();

        // Cluster overview
        @SuppressWarnings("unchecked")
        Map<String, Object> cluster = fetchFromRabbitMQ("/api/overview", Map.class);

        Map<String, Object> overview = new LinkedHashMap<>();
        overview.put("queues", queues);
        overview.put("totalQueues", queues.size());
        overview.put("totalMessages", totalMessages);
        overview.put("totalConsumers", totalConsumers);
        overview.put("totalDlqMessages", totalDlqMessages);
        overview.put("healthyCount", statusCounter[STATUS_HEALTHY]);
        overview.put("warningCount", statusCounter[STATUS_WARNING]);
        overview.put("criticalCount", statusCounter[STATUS_CRITICAL]);
        overview.put("clusterName", cluster != null ? cluster.getOrDefault("cluster_name", "unknown") : "unreachable");
        overview.put("rabbitmqVersion", cluster != null
                ? cluster.getOrDefault("rabbitmq_version", cluster.getOrDefault("product_version", "unknown"))
                : "unreachable");

        return Result.ok(overview);
    }

    /** 把一条队列 summary 的状态累加进 {@code [healthy, warning, critical]} 计数桶。 */
    private static void countStatus(Map<String, Object> summary, int[] counter) {
        String status = Objects.toString(summary.get("status"), "healthy");
        switch (status) {
            case "warning" -> counter[STATUS_WARNING]++;
            case "critical" -> counter[STATUS_CRITICAL]++;
            default -> counter[STATUS_HEALTHY]++;
        }
    }

    /**
     * Detailed information for a single queue.
     */
    @GetMapping("/queue/{name}")
    public Result<Map<String, Object>> getQueueDetail(@PathVariable String name) {
        String validName = validateQueueName(name);
        Map<String, Object> queue = fetchFromRabbitMQ(
                "/api/queues/" + DEFAULT_VHOST + "/" + validName, Map.class);
        if (queue == null) {
            return Result.fail(HTTP_NOT_FOUND, "队列不存在或 RabbitMQ 不可达: " + validName);
        }

        Map<String, Object> detail = buildQueueDetail(validName, queue);

        // Message samples (non-destructive peek)
        List<Map<String, Object>> samples = peekMessages(validName, QUEUE_DETAIL_SAMPLE_COUNT, false);
        detail.put("messageSamples", samples);

        return Result.ok(detail);
    }

    /**
     * Non-destructive message peek — preview messages without consuming them.
     * Uses {@code ackmode=ack_requeue_true} so messages remain in the queue.
     */
    @GetMapping("/queue/{name}/peek")
    public Result<Map<String, Object>> peekQueueMessages(
            @PathVariable String name,
            @RequestParam(defaultValue = "10") int count) {
        String validName = validateQueueName(name);
        int safeCount = Math.min(count, PEEK_SAMPLE_LIMIT);

        List<Map<String, Object>> messages = peekMessages(validName, safeCount, true);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("queueName", validName);
        result.put("count", messages.size());
        result.put("messages", messages);
        return Result.ok(result);
    }

    /**
     * Retry ALL messages in a DLQ.
     * <p>
     * Uses non-destructive peek ({@code ack_requeue_true}) to read messages,
     * republishs each to the original exchange, then consumes only the
     * successfully republished count. Failed messages stay in the DLQ.
     * If the DLQ has more than {@code RETRY_BATCH_MAX} messages, the
     * remaining count is returned in {@code remainingCount}.
     */
    @PostMapping("/dlq/{queueName}/retry")
    public Result<Map<String, Object>> retryDlqAll(@PathVariable String queueName) {
        String validName = validateQueueName(queueName);
        if (!validName.endsWith(".dlq")) {
            return Result.fail(HTTP_BAD_REQUEST, "不是有效的死信队列名称: " + validName);
        }
        String targetQueue = validName.replace(".dlq", ".queue");

        // Peek messages non-destructively (ack_requeue_true)
        List<Map<String, Object>> messages = peekForRetry(validName, RETRY_BATCH_MAX);
        if (messages.isEmpty()) {
            return Result.ok(Map.of("queueName", validName, "targetQueue", targetQueue,
                    "retriedCount", 0, "message", "死信队列为空"));
        }

        Result<Map<String, Object>> result = doRetryMessages(validName, targetQueue, messages);

        // Report remaining messages if the DLQ had more than RETRY_BATCH_MAX
        long remainingCount = getQueueMessageCount(validName);
        if (remainingCount > 0) {
            Map<String, Object> data = new LinkedHashMap<>(result.getData() != null ? result.getData() : Map.of());
            data.put("remainingCount", remainingCount);
            data.put("message", "重试数量超过限制(" + RETRY_BATCH_MAX + ")，剩余 " + remainingCount + " 条消息未重试");
            return Result.ok(data);
        }
        return result;
    }

    /**
     * Retry a SINGLE message from a DLQ by its index (0-based order in the queue).
     * <p>
     * Peeks (non-destructive) {@code index+1} messages to reach the target,
     * republishs the target to the original exchange, then consumes all
     * peeked messages and re-publishes the non-target messages back to the
     * DLQ to preserve them.
     */
    @PostMapping("/dlq/{queueName}/retry/{index}")
    public Result<Map<String, Object>> retryDlqSingle(
            @PathVariable String queueName,
            @PathVariable int index) {
        String validName = validateQueueName(queueName);
        if (!validName.endsWith(".dlq")) {
            return Result.fail(HTTP_BAD_REQUEST, "不是有效的死信队列名称: " + validName);
        }
        if (index < 0) {
            return Result.fail(HTTP_BAD_REQUEST, "index 必须 >= 0");
        }
        String targetQueue = validName.replace(".dlq", ".queue");

        // Peek (non-destructive) index+1 messages to reach the target
        List<Map<String, Object>> messages = peekForRetry(validName, index + 1);
        if (messages.size() <= index) {
            return Result.fail(HTTP_NOT_FOUND, "消息索引超出范围，队列中仅有 " + messages.size() + " 条消息");
        }

        Map<String, Object> target = messages.get(index);
        List<Map<String, Object>> nonTargets = new ArrayList<>(messages.subList(0, index));

        int success = 0;
        int fail = 0;
        List<String> errors = new ArrayList<>();
        boolean targetRepublished = false;

        // Republish the target message first (before consuming anything)
        try {
            republishToTarget(target, targetQueue);
            targetRepublished = true;
            success = 1;
        } catch (Exception e) {
            fail = 1;
            errors.add(e.getMessage());
        }

        // Consume all peeked messages from the DLQ (removes them from the queue)
        consumeMessages(validName, messages.size());

        // Re-publish non-target messages back to the DLQ to preserve them
        for (Map<String, Object> nonTarget : nonTargets) {
            try {
                republishToQueue(validName, nonTarget);
            } catch (Exception e) {
                log.error("Failed to re-publish non-target message back to DLQ {}: {}", validName, e.getMessage());
            }
        }

        // If the target republish failed, re-publish it back to the DLQ too
        if (!targetRepublished) {
            try {
                republishToQueue(validName, target);
            } catch (Exception e) {
                log.error("Failed to re-publish failed target back to DLQ {}: {}", validName, e.getMessage());
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("queueName", validName);
        result.put("targetQueue", targetQueue);
        result.put("retriedCount", success);
        result.put("failedCount", fail);
        if (!errors.isEmpty()) {
            result.put("errors", errors);
        }
        return Result.ok(result);
    }

    /**
     * Health check: verify RabbitMQ connectivity.
     */
    @GetMapping("/health")
    public Result<Map<String, Object>> health() {
        Map<String, Object> info = new LinkedHashMap<>();
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> overview = restTemplate.exchange(
                    rabbitmqMgmtBaseUrl + "/api/overview", HttpMethod.GET,
                    new HttpEntity<>(basicAuthHeaders()), Map.class).getBody();

            info.put("connected", true);
            info.put("clusterName", overview != null ? overview.getOrDefault("cluster_name", "unknown") : "unknown");
            info.put("rabbitmqVersion", overview != null
                    ? overview.getOrDefault("rabbitmq_version", overview.getOrDefault("product_version", "unknown"))
                    : "unknown");

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> nodes = fetchFromRabbitMQ("/api/nodes", List.class);
            if (nodes != null && !nodes.isEmpty()) {
                Map<String, Object> node = nodes.get(0);
                info.put("nodeRunning", isNodeRunning(node.get("running")));
                info.put("memUsed", node.get("mem_used"));
                info.put("diskFree", node.get("disk_free"));
            }
            return Result.ok(info);
        } catch (Exception e) {
            info.put("connected", false);
            info.put("error", e.getMessage());
            return Result.ok(info);
        }
    }

    /**
     * 判断节点是否运行中。
     *
     * <p>RabbitMQ Management API 的 {@code /api/nodes} 返回的 {@code running} 是<b>布尔值</b>
     * （例如 {@code "running": true}），而队列的 {@code state} 才是字符串 {@code "running"}。
     * 这里曾经直接写 {@code "running".equals(node.get("running"))}，布尔 {@code true}
     * 转成字符串是 {@code "true"}，永远不等于 {@code "running"} —— 于是健康面板恒报节点未运行，
     * 运维会把它当成集群故障去排查，而实际上节点一切正常。
     *
     * <p>兼容两种形态：布尔直接取值；字符串则接受 {@code "true"} 与 {@code "running"}。
     */
    static boolean isNodeRunning(Object running) {
        if (running instanceof Boolean runningFlag) {
            return runningFlag;
        }
        String text = Objects.toString(running, "");
        return "true".equalsIgnoreCase(text) || "running".equalsIgnoreCase(text);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Private helpers
    // ═══════════════════════════════════════════════════════════════════════

    private Map<String, Object> buildQueueSummary(Map<String, Object> q, List<Map<String, Object>> allQueues) {
        String name = Objects.toString(q.get("name"), "");
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("name", name);
        summary.put("vhost", q.get("vhost"));

        long messages = getLong(q, "messages", 0);
        long ready = getLong(q, "messages_ready", 0);
        long unacked = getLong(q, "messages_unacknowledged", 0);
        int consumers = getInt(q, "consumers", 0);
        String state = Objects.toString(q.get("state"), "unknown");

        summary.put("messages", messages);
        summary.put("messagesReady", ready);
        summary.put("messagesUnacked", unacked);
        summary.put("consumers", consumers);
        summary.put("state", state);

        // DLQ info — look up corresponding .dlq queue from the pre-fetched queue list
        String dlqName = name.endsWith(".dlq") ? name : name.replaceAll("\\.queue$", ".dlq");
        if (!dlqName.equals(name) && allQueues != null) {
            Map<String, Object> dlq = allQueues.stream()
                    .filter(dq -> dlqName.equals(Objects.toString(dq.get("name"), "")))
                    .findFirst().orElse(null);
            if (dlq != null) {
                summary.put("dlqName", dlqName);
                summary.put("dlqMessages", getLong(dlq, "messages", 0));
            }
        }
        summary.putIfAbsent("dlqName", "");
        summary.putIfAbsent("dlqMessages", 0L);

        // Status
        boolean isDlq = name.endsWith(".dlq");
        if ("running".equalsIgnoreCase(state)) {
            if (messages > 100) {
                summary.put("status", "critical");
            } else if (messages > WARNING_MESSAGE_THRESHOLD
                    || (isDlq && messages > 0)
                    || (getLong(summary, "dlqMessages", 0) > 0)) {
                // 死信队列自身的积压同样要告警：DLQ 里每多一条消息，就意味着有一条业务消息
                // 投递失败过。这里曾只按普通队列的 50 条阈值判断，导致 7 条死信的孤儿 DLQ
                // 在运维面板上显示「健康」——只有超过 50 条才变色，而那时已经积压很久了。
                summary.put("status", "warning");
            } else {
                summary.put("status", "healthy");
            }
        } else {
            summary.put("status", "critical");
        }

        // Message rates
        Map<String, Object> msgStats = getMap(q, "message_stats");
        if (msgStats != null) {
            summary.put("publishRate", extractRate(msgStats, "publish_details"));
            summary.put("deliverRate", extractRate(msgStats, "deliver_get_details"));
        } else {
            summary.put("publishRate", 0.0);
            summary.put("deliverRate", 0.0);
        }

        return summary;
    }

    private Map<String, Object> buildQueueDetail(String name, Map<String, Object> queue) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("name", name);
        detail.put("vhost", queue.get("vhost"));
        detail.put("state", queue.get("state"));
        detail.put("durable", queue.get("durable"));
        detail.put("autoDelete", queue.get("auto_delete"));
        detail.put("messages", getLong(queue, "messages", 0));
        detail.put("messagesReady", getLong(queue, "messages_ready", 0));
        detail.put("messagesUnacked", getLong(queue, "messages_unacknowledged", 0));
        detail.put("consumers", getInt(queue, "consumers", 0));
        detail.put("memory", queue.get("memory"));
        detail.put("messageBytes", queue.get("message_bytes"));

        Map<String, Object> msgStats = getMap(queue, "message_stats");
        if (msgStats != null) {
            detail.put("publishRate", extractRate(msgStats, "publish_details"));
            detail.put("deliverRate", extractRate(msgStats, "deliver_get_details"));
        }

        Map<String, Object> args = getMap(queue, "arguments");
        if (args != null) {
            detail.put("deadLetterExchange", args.getOrDefault("x-dead-letter-exchange", "N/A"));
            detail.put("messageTtl", args.getOrDefault("x-message-ttl", "N/A"));
        }
        return detail;
    }

    /**
     * Peek messages without consuming — uses {@code ack_requeue_true}.
     * When {@code includePayload} is false, payload is omitted for performance.
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> peekMessages(String queueName, int count, boolean includePayload) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("count", Math.min(count, PEEK_SAMPLE_LIMIT));
        body.put("ackmode", "ack_requeue_true");  // NON-DESTRUCTIVE
        body.put("encoding", "auto");
        body.put("truncate", TRUNCATE_PAYLOAD_LIMIT);

        try {
            HttpHeaders headers = basicAuthHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            ResponseEntity<List> resp = restTemplate.exchange(
                    rabbitmqMgmtBaseUrl + "/api/queues/" + DEFAULT_VHOST + "/" + queueName + "/get",
                    HttpMethod.POST, new HttpEntity<>(body, headers), List.class);
            List<Map<String, Object>> respBody = resp.getBody();
            List<Map<String, Object>> raw = respBody != null ? respBody : List.of();
            return raw.stream().map(m -> sanitizeMessage(m, includePayload)).toList();
        } catch (Exception e) {
            log.warn("Failed to peek messages from {}: {}", queueName, e.getMessage());
            return List.of();
        }
    }

    /**
     * Consume messages from a queue — uses {@code ack_requeue_false}.
     * Only used for DLQ retry operations.
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> consumeMessages(String queueName, int count) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("count", Math.min(count, RETRY_BATCH_MAX));
        body.put("ackmode", "ack_requeue_false");  // DESTRUCTIVE — consumed
        body.put("encoding", "auto");
        body.put("truncate", TRUNCATE_PAYLOAD_LIMIT);

        try {
            HttpHeaders headers = basicAuthHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            ResponseEntity<List> resp = restTemplate.exchange(
                    rabbitmqMgmtBaseUrl + "/api/queues/" + DEFAULT_VHOST + "/" + queueName + "/get",
                    HttpMethod.POST, new HttpEntity<>(body, headers), List.class);
            return resp.getBody() != null ? resp.getBody() : List.of();
        } catch (Exception e) {
            log.warn("Failed to consume messages from {}: {}", queueName, e.getMessage());
            return List.of();
        }
    }

    /** Strip verbose RabbitMQ internals, keep only useful fields. */
    private Map<String, Object> sanitizeMessage(Map<String, Object> raw, boolean includePayload) {
        Map<String, Object> clean = new LinkedHashMap<>();
        clean.put("payloadBytes", raw.get("payload_bytes"));
        clean.put("redelivered", raw.get("redelivered"));
        clean.put("messageCount", raw.get("message_count"));

        if (includePayload) {
            String payload = Objects.toString(raw.get("payload"), "");
            // Try to pretty-print if JSON
            clean.put("payload", formatPayload(payload));
        }

        // Extract useful headers
        @SuppressWarnings("unchecked")
        Map<String, Object> props = getMap(raw, "properties");
        if (props != null) {
            clean.put("contentType", props.getOrDefault("content_type", "N/A"));
            clean.put("messageId", props.getOrDefault("message_id", "N/A"));
            clean.put("timestamp", props.getOrDefault("timestamp", "N/A"));
            @SuppressWarnings("unchecked")
            Map<String, Object> headers = getMap(props, "headers");
            if (headers != null) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> xdeaths = (List<Map<String, Object>>) headers.get("x-death");
                if (xdeaths != null && !xdeaths.isEmpty()) {
                    Map<String, Object> death = xdeaths.get(0);
                    clean.put("deathReason", death.getOrDefault("reason", "N/A"));
                    clean.put("deathQueue", death.getOrDefault("queue", "N/A"));
                    clean.put("deathTime", death.getOrDefault("time", "N/A"));
                }
            }
        }
        return clean;
    }

    private String formatPayload(String payload) {
        if (payload == null || payload.isBlank()) {
            return "";
        }
        try {
            // Try JSON pretty-print
            com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            Object json = mapper.readValue(payload, Object.class);
            return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(json);
        } catch (Exception e) {
            return payload; // Return as-is if not JSON
        }
    }

    /**
     * Retry messages: peek (non-destructive) was already done by the caller.
     * Republishs each message to the original exchange, then consumes all
     * peeked messages from the DLQ and re-publishes failed ones back to
     * the DLQ to prevent message loss.
     */
    private Result<Map<String, Object>> doRetryMessages(
            String dlqName, String targetQueue, List<Map<String, Object>> messages) {
        int success = 0;
        int fail = 0;
        List<String> errors = new ArrayList<>();
        List<Map<String, Object>> failedMessages = new ArrayList<>();

        for (Map<String, Object> msg : messages) {
            try {
                republishToTarget(msg, targetQueue);
                success++;
            } catch (Exception e) {
                fail++;
                errors.add(e.getMessage());
                failedMessages.add(msg);
            }
        }

        // Consume all peeked messages from the DLQ (they were peeked with ack_requeue_true)
        consumeMessages(dlqName, messages.size());

        // Re-publish failed messages back to the DLQ to prevent loss
        for (Map<String, Object> failedMsg : failedMessages) {
            try {
                republishToQueue(dlqName, failedMsg);
            } catch (Exception e) {
                log.error("Failed to re-publish failed message back to DLQ {}: {}", dlqName, e.getMessage());
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("queueName", dlqName);
        result.put("targetQueue", targetQueue);
        result.put("retriedCount", success);
        result.put("failedCount", fail);
        if (!errors.isEmpty()) {
            result.put("errors", errors);
        }
        return Result.ok(result);
    }

    /**
     * Peek messages for retry — non-destructive ({@code ack_requeue_true})
     * with a limit up to {@code RETRY_BATCH_MAX}. Includes payload and
     * original properties needed for republish.
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> peekForRetry(String queueName, int count) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("count", Math.min(count, RETRY_BATCH_MAX));
        body.put("ackmode", "ack_requeue_true");  // NON-DESTRUCTIVE
        body.put("encoding", "auto");
        body.put("truncate", TRUNCATE_PAYLOAD_LIMIT);

        try {
            HttpHeaders headers = basicAuthHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            ResponseEntity<List> resp = restTemplate.exchange(
                    rabbitmqMgmtBaseUrl + "/api/queues/" + DEFAULT_VHOST + "/" + queueName + "/get",
                    HttpMethod.POST, new HttpEntity<>(body, headers), List.class);
            return resp.getBody() != null ? resp.getBody() : List.of();
        } catch (Exception e) {
            log.warn("Failed to peek messages for retry from {}: {}", queueName, e.getMessage());
            return List.of();
        }
    }

    /**
     * Republish a message to its original exchange (extracted from x-death headers).
     * Falls back to the default flight exchange and target queue routing key.
     */
    @SuppressWarnings("unchecked")
    private void republishToTarget(Map<String, Object> msg, String targetQueue) {
        Map<String, Object> props = getMap(msg, "properties");
        Map<String, Object> headers = props != null ? getMap(props, "headers") : null;

        String exchange = "flight.exchange";
        String routingKey = targetQueue.replace(".queue", "");

        if (headers != null) {
            List<Map<String, Object>> xdeaths = (List<Map<String, Object>>) headers.get("x-death");
            if (xdeaths != null && !xdeaths.isEmpty()) {
                Map<String, Object> death = xdeaths.get(0);
                exchange = Objects.toString(death.getOrDefault("exchange", exchange), exchange);
                List<String> rkList = (List<String>) death.get("routing-keys");
                if (rkList != null && !rkList.isEmpty()) {
                    routingKey = rkList.get(0);
                }
            }
        }

        String payload = Objects.toString(msg.get("payload"), "");
        Map<String, Object> publishBody = new LinkedHashMap<>();
        publishBody.put("properties", Map.of());
        publishBody.put("routing_key", routingKey);
        publishBody.put("payload", payload);
        publishBody.put("payload_encoding", "string");

        postToRabbitMQ("/api/exchanges/" + DEFAULT_VHOST + "/" + exchange + "/publish", publishBody);
    }

    /**
     * Re-publish a message back to a specific queue via the default exchange
     * (amq.default). Used to preserve messages that should stay in the DLQ.
     */
    private void republishToQueue(String queueName, Map<String, Object> msg) {
        String payload = Objects.toString(msg.get("payload"), "");
        Map<String, Object> publishBody = new LinkedHashMap<>();
        publishBody.put("properties", Map.of());
        publishBody.put("routing_key", queueName);
        publishBody.put("payload", payload);
        publishBody.put("payload_encoding", "string");

        postToRabbitMQ("/api/exchanges/" + DEFAULT_VHOST + "/amq.default/publish", publishBody);
    }

    /** Get the current message count for a queue. */
    @SuppressWarnings("unchecked")
    private long getQueueMessageCount(String queueName) {
        Map<String, Object> queue = fetchFromRabbitMQ(
                "/api/queues/" + DEFAULT_VHOST + "/" + queueName, Map.class);
        return queue != null ? getLong(queue, "messages", 0) : 0;
    }

    // ── HTTP helpers ──────────────────────────────────────────────────────

    private HttpHeaders basicAuthHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        String auth = rabbitmqUsername + ":" + rabbitmqPassword;
        headers.set("Authorization", "Basic "
                + Base64.getEncoder().encodeToString(auth.getBytes(StandardCharsets.UTF_8)));
        return headers;
    }

    @SuppressWarnings("unchecked")
    private <T> T fetchFromRabbitMQ(String path, Class<T> responseType) {
        try {
            ResponseEntity<T> resp = restTemplate.exchange(rabbitmqMgmtBaseUrl + path,
                    HttpMethod.GET, new HttpEntity<>(basicAuthHeaders()), responseType);
            return resp.getBody();
        } catch (Exception e) {
            log.warn("RabbitMQ API call failed: {} - {}", path, e.getMessage());
            return null;
        }
    }

    private void postToRabbitMQ(String path, Object body) {
        HttpHeaders headers = basicAuthHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        restTemplate.exchange(rabbitmqMgmtBaseUrl + path, HttpMethod.POST,
                new HttpEntity<>(body, headers), Map.class);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> getMap(Map<String, Object> source, String key) {
        Object val = source.get(key);
        return val instanceof Map ? (Map<String, Object>) val : null;
    }

    private long getLong(Map<String, Object> source, String key, long def) {
        Object val = source.get(key);
        return val instanceof Number n ? n.longValue() : def;
    }

    private int getInt(Map<String, Object> source, String key, int def) {
        Object val = source.get(key);
        return val instanceof Number n ? n.intValue() : def;
    }

    @SuppressWarnings("unchecked")
    private double extractRate(Map<String, Object> stats, String key) {
        Object details = stats.get(key);
        if (details instanceof Map) {
            Object rate = ((Map<String, Object>) details).get("rate");
            if (rate instanceof Number n) {
                return n.doubleValue();
            }
        }
        return 0.0;
    }
}