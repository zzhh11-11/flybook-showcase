package com.flight.util;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public final class SecurityUtil {

    private SecurityUtil() {
    }

    public static Long getCurrentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            throw new IllegalStateException("User not authenticated");
        }
        Object principal = auth.getPrincipal();
        if (principal instanceof Long longId) {
            return longId;
        }
        throw new IllegalStateException("User not authenticated");
    }

    /**
     * 获取当前登录用户的 publicId。
     * <p>
     * JwtAuthFilter 在认证通过后会将 publicId 写入 Authentication 的 details 中，
     * 因此可以直接从 SecurityContext 读取，无需再次解析 JWT。
     */
    public static String getCurrentPublicId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            throw new IllegalStateException("User not authenticated");
        }
        Object details = auth.getDetails();
        if (details instanceof String publicId) {
            return publicId;
        }
        throw new IllegalStateException("User publicId not available");
    }
}
