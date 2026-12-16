package com.flight.controller;

import com.flight.dto.response.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Server time endpoint for health checks and client time synchronization.
 * <p>
 * Returns the current time in Asia/Shanghai timezone as an ISO-8601 string
 * with an explicit UTC offset (e.g. {@code 2026-07-03T12:00:00+08:00}).
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class TimeController {

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");

    @GetMapping("/api/time/current")
    public Result<String> current() {
        String now = ZonedDateTime.now(SHANGHAI_ZONE)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        return Result.ok(now);
    }
}