package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flight.entity.AuditLog;
import com.flight.entity.Flight;
import com.flight.entity.Order;
import com.flight.mapper.AuditLogMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.OrderMapper;
import com.flight.mapper.UserMapper;
import com.flight.util.DataMaskingUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Export service for generating CSV/Excel reports.
 *
 * <p>Two patterns are supported:
 * <ul>
 *   <li><b>Streaming (legacy):</b> {@link #exportOrdersToCsv(Writer)} streams
 *       CSV rows directly to a {@link Writer} (e.g. {@code HttpServletResponse})
 *       using pagination, avoiding large in-memory buffering.</li>
 *   <li><b>S3-backed (recommended):</b> {@link #exportOrdersToCsvS3()} stores
 *       the CSV in S3/MinIO and returns a pre-signed download URL, avoiding
 *       large in-memory response buffering on the application server.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExportService {

    private static final int EXPORT_BATCH_SIZE = 1000;

    /** Hard cap for audit log exports to prevent unbounded memory usage. */
    private static final int AUDIT_LOG_EXPORT_LIMIT = 10000;

    private final OrderMapper orderMapper;
    private final FlightMapper flightMapper;
    private final UserMapper userMapper;
    private final AuditLogMapper auditLogMapper;
    private final FileStorageService fileStorageService;

    /**
     * @deprecated Use {@link #exportOrdersToCsvS3()} for production to store
     *             exports in S3 and return a pre-signed URL.
     */
    public void exportOrdersToCsv(Writer writer) throws IOException {
        writer.write("订单号,用户ID,航班ID,乘客姓名,身份证号,价格,状态,创建时间,支付时间\n");
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .orderByDesc(Order::getCreatedAt);
        long current = 1;
        while (true) {
            Page<Order> page = orderMapper.selectPage(
                    new Page<>(current, EXPORT_BATCH_SIZE), wrapper);
            List<Order> orders = page.getRecords();
            if (orders.isEmpty()) {
                break;
            }
            for (Order o : orders) {
                writer.write(String.format("%s,%d,%d,%s,%s,%s,%s,%s,%s%n",
                        escapeCsv(o.getOrderNo()),
                        o.getUserId(),
                        o.getFlightId(),
                        escapeCsv(o.getPassengerName()),
                        escapeCsv(DataMaskingUtil.maskIdCard(o.getPassengerIdCard())),
                        o.resolvePaidAmount(),
                        o.getStatus(),
                        o.getCreatedAt(),
                        o.getPaidAt() != null ? o.getPaidAt() : ""));
            }
            if (orders.size() < EXPORT_BATCH_SIZE) {
                break;
            }
            current++;
        }
    }

    /**
     * Export audit logs to CSV, streaming directly to the given {@link Writer}.
     *
     * <p>Supports optional filtering by {@code userId}, {@code action}, and a
     * half-open date range {@code [startDate 00:00, endDate+1 00:00)}. Results
     * are capped at {@link #AUDIT_LOG_EXPORT_LIMIT} (10000) rows, ordered by
     * {@code createdAt} descending, to prevent unbounded memory use.</p>
     *
     * <p>CSV columns (in order): {@code id,userId,username,action,targetType,
     * targetId,detail,status,ipAddress,createdAt}.</p>
     *
     * @param writer    destination writer (typically {@code HttpServletResponse#getWriter()})
     * @param userId    optional filter by operator user id (null = no filter)
     * @param action    optional filter by action type, e.g. {@code LOGIN_SUCCESS} (null/blank = no filter)
     * @param startDate optional inclusive start date (null = no lower bound)
     * @param endDate   optional inclusive end date (null = no upper bound)
     * @throws IOException if writing fails
     */
    public void exportAuditLogsToCsv(Writer writer, Long userId, String action,
                                     LocalDate startDate, LocalDate endDate) throws IOException {
        writer.write("id,userId,username,action,targetType,targetId,detail,status,ipAddress,createdAt\n");
        LambdaQueryWrapper<AuditLog> wrapper = new LambdaQueryWrapper<AuditLog>()
                .eq(userId != null, AuditLog::getUserId, userId)
                .like(action != null && !action.isBlank(), AuditLog::getAction, action)
                .orderByDesc(AuditLog::getCreatedAt)
                .last("LIMIT " + AUDIT_LOG_EXPORT_LIMIT);
        if (startDate != null) {
            wrapper.ge(AuditLog::getCreatedAt, startDate.atStartOfDay());
        }
        if (endDate != null) {
            wrapper.lt(AuditLog::getCreatedAt, endDate.plusDays(1).atStartOfDay());
        }
        List<AuditLog> logs = auditLogMapper.selectList(wrapper);
        for (AuditLog log : logs) {
            writer.write(String.format("%s,%s,%s,%s,%s,%s,%s,%s,%s,%s%n",
                    log.getId() != null ? log.getId() : "",
                    log.getUserId() != null ? log.getUserId() : "",
                    escapeCsv(log.getUsername()),
                    escapeCsv(log.getAction()),
                    escapeCsv(log.getTargetType()),
                    log.getTargetId() != null ? log.getTargetId() : "",
                    escapeCsv(log.getDetail()),
                    escapeCsv(log.getStatus()),
                    escapeCsv(log.getIpAddress()),
                    log.getCreatedAt() != null ? log.getCreatedAt() : ""));
        }
    }

    /**
     * @deprecated Use {@link #exportFlightsToCsvS3()} for production.
     */
    public void exportFlightsToCsv(Writer writer) throws IOException {
        writer.write("航班号,航司ID,出发机场ID,到达机场ID,出发时间,到达时间,状态,机型\n");
        LambdaQueryWrapper<Flight> wrapper = new LambdaQueryWrapper<Flight>()
                .orderByDesc(Flight::getDepartureTime);
        long current = 1;
        while (true) {
            Page<Flight> page = flightMapper.selectPage(
                    new Page<>(current, EXPORT_BATCH_SIZE), wrapper);
            List<Flight> flights = page.getRecords();
            if (flights.isEmpty()) {
                break;
            }
            for (Flight f : flights) {
                writer.write(String.format("%s,%d,%d,%d,%s,%s,%s,%s%n",
                        escapeCsv(f.getFlightNo()),
                        f.getAirlineId(),
                        f.getDepartureAirportId(),
                        f.getArrivalAirportId(),
                        f.getDepartureTime(),
                        f.getArrivalTime(),
                        f.getStatus(),
                        escapeCsv(f.getAircraftType() != null ? f.getAircraftType() : "")));
            }
            if (flights.size() < EXPORT_BATCH_SIZE) {
                break;
            }
            current++;
        }
    }

    // ========================================================================
    // S3-backed export methods (store in S3, return pre-signed URL)
    // ========================================================================

    /**
     * Export orders to CSV, store in S3/MinIO, and return a pre-signed download URL.
     *
     * <p>Uses a temp file to stream the CSV content, avoiding OOM on large
     * datasets. The temp file is deleted after upload (or on failure).</p>
     *
     * @return map with "objectKey" and "downloadUrl"
     * @throws IOException if file storage is unavailable
     */
    public Map<String, String> exportOrdersToCsvS3() throws IOException {
        Path tempFile = Files.createTempFile("orders-export-", ".csv");
        try {
            try (Writer writer = new OutputStreamWriter(
                    Files.newOutputStream(tempFile), StandardCharsets.UTF_8)) {
                exportOrdersToCsv(writer);
            }
            try (var inputStream = Files.newInputStream(tempFile)) {
                return fileStorageService.storeExport("orders", inputStream, "text/csv", "csv");
            }
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    /**
     * Export flights to CSV, store in S3/MinIO, and return a pre-signed download URL.
     *
     * <p>Uses a temp file to stream the CSV content, avoiding OOM on large
     * datasets. The temp file is deleted after upload (or on failure).</p>
     *
     * @return map with "objectKey" and "downloadUrl"
     * @throws IOException if file storage is unavailable
     */
    public Map<String, String> exportFlightsToCsvS3() throws IOException {
        Path tempFile = Files.createTempFile("flights-export-", ".csv");
        try {
            try (Writer writer = new OutputStreamWriter(
                    Files.newOutputStream(tempFile), StandardCharsets.UTF_8)) {
                exportFlightsToCsv(writer);
            }
            try (var inputStream = Files.newInputStream(tempFile)) {
                return fileStorageService.storeExport("flights", inputStream, "text/csv", "csv");
            }
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    /**
     * Escape a value for CSV output.
     *
     * <p>Delegates to {@link com.flight.util.CsvUtils#escapeCsv(String)}, the single shared
     * implementation. It covers structural escaping (comma/quote/CR/LF) and CSV formula
     * injection, including the two bypasses this local copy used to have: a formula prefixed
     * with a leading blank ({@code "\t=1+1"}) escaped the {@code charAt(0)} check, and a bare
     * {@code \r} was not quoted, so Excel would break the line there and an attacker could
     * forge extra CSV rows.</p>
     */
    private String escapeCsv(String value) {
        return com.flight.util.CsvUtils.escapeCsv(value);
    }
}