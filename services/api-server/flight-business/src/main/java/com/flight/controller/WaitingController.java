package com.flight.controller;

import com.flight.dto.request.WaitlistJoinRequest;
import com.flight.dto.response.Result;
import com.flight.entity.WaitingQueue;
import com.flight.service.WaitingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

import static com.flight.util.SecurityUtil.getCurrentUserId;

@RestController
@RequestMapping("/api/waiting")
@RequiredArgsConstructor
public class WaitingController {

    private final WaitingService waitingService;

    @PostMapping("/join")
    public Result<WaitingQueue> join(@Valid @RequestBody WaitlistJoinRequest request) {
        Long userId = getCurrentUserId();
        WaitingQueue wq = waitingService.joinQueue(request.flightId(), userId, request.cabinClassId());
        return Result.ok(wq);
    }

    @GetMapping("/my")
    public Result<List<WaitingQueue>> myQueue() {
        Long userId = getCurrentUserId();
        return Result.ok(waitingService.myQueue(userId));
    }

    @GetMapping("/status")
    public Result<WaitingQueue> status(@RequestParam Long flightId) {
        Long userId = getCurrentUserId();
        WaitingQueue wq = waitingService.myStatus(userId, flightId);
        return Result.ok(wq);
    }

    @PostMapping("/{id}/cancel")
    public Result<Void> cancel(@PathVariable Long id) {
        Long userId = getCurrentUserId();
        waitingService.cancelQueue(id, userId);
        return Result.ok(null);
    }

    // ──────────────────────── V8.0 New Endpoints ────────────────────────

    /**
     * Batch query: return all waitlist records for the current user
     * with enriched flight info, position, waiting count ahead, and estimated wait time.
     */
    @GetMapping("/my-status")
    public Result<List<Map<String, Object>>> myStatusList() {
        Long userId = getCurrentUserId();
        List<Map<String, Object>> statusList = waitingService.getAllWaitlistStatus(userId);
        return Result.ok(statusList);
    }

    /**
     * Update the notification confirmation window timeout for a queue entry.
     * Accepts 15, 30, or 60 minutes.
     */
    @PatchMapping("/{id}/timeout")
    public Result<Map<String, Object>> updateTimeout(
            @PathVariable Long id,
            @RequestBody Map<String, Integer> body) {
        Long userId = getCurrentUserId();
        Integer timeout = body.get("timeoutMinutes");
        if (timeout == null) {
            return Result.fail("timeoutMinutes不能为空");
        }
        int newTimeout = waitingService.updateTimeout(id, userId, timeout);
        return Result.ok(Map.of("queueId", id, "timeoutMinutes", newTimeout));
    }
}
