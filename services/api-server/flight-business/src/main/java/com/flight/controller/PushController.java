package com.flight.controller;

import com.flight.dto.response.Result;
import com.flight.service.PushService;
import com.flight.service.PushService.PushSubscription;
import com.flight.util.SecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Web Push notification subscription API.
 * <p>
 * Endpoints follow the standard Push API flow:
 * 1. GET /api/push/vapid-public-key — fetch the server's VAPID public key
 * 2. POST /api/push/subscribe — store the browser's push subscription
 * 3. POST /api/push/unsubscribe — remove the subscription
 */
@RestController
@RequestMapping("/api/push")
@RequiredArgsConstructor
public class PushController {

    private static final int HTTP_OK = 200;

    private final PushService pushService;

    /**
     * Returns the VAPID public key (URL-safe base64, uncompressed EC point).
     * The browser uses this key when calling pushManager.subscribe().
     */
    @GetMapping("/vapid-public-key")
    public Result<String> getVapidPublicKey() {
        return Result.ok(pushService.getVapidPublicKey());
    }

    /**
     * Store the browser's push subscription for the authenticated user.
     */
    @PostMapping("/subscribe")
    public Result<Void> subscribe(@RequestBody PushSubscription subscription) {
        Long userId = SecurityUtil.getCurrentUserId();
        pushService.subscribe(userId, subscription);
        return new Result<>(HTTP_OK, "已订阅推送通知", null);
    }

    /**
     * Remove the push subscription for the authenticated user.
     */
    @PostMapping("/unsubscribe")
    public Result<Void> unsubscribe() {
        Long userId = SecurityUtil.getCurrentUserId();
        pushService.unsubscribe(userId);
        return new Result<>(HTTP_OK, "已取消推送通知", null);
    }
}