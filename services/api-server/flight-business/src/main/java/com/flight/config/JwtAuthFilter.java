package com.flight.config;

import com.flight.service.UserService;
import com.flight.util.CallerTokenResolver;
import com.flight.util.JwtUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * JWT authentication filter.
 *
 * <p>Reads the access token from the {@code Authorization: Bearer} header first
 * (for backward compatibility and tests), then falls back to the
 * {@code access_token} HttpOnly cookie. The cookie is the primary transport
 * after the migration away from localStorage token storage.</p>
 */
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtUtil jwtUtil;
    private final UserService userService;

    public JwtAuthFilter(JwtUtil jwtUtil, UserService userService) {
        this.jwtUtil = jwtUtil;
        this.userService = userService;
    }

    /**
     * 公开端点：即使请求带着一个「已失效」的令牌，也必须让请求继续走下去，
     * 只是不建立认证上下文（降级为匿名请求）。
     *
     * <p>为什么必须这样：Spring Security 的 {@code permitAll()} 只在授权阶段生效，
     * 而本过滤器跑在授权之前。如果过滤器对失效令牌直接写 401 并 return，
     * 那么 {@code /api/auth/login}、{@code /api/auth/refresh}、
     * {@code /api/auth/forgot-password} 这些<b>本来就不需要登录</b>的接口
     * 也会被 401 拦死 —— 用户既登录不了、也刷新不了、也重置不了密码，
     * 唯一出路是手动清 Cookie，形成永久性锁定。</p>
     *
     * <p>真实触发路径：修改密码 / 重置密码 / 管理员重置密码都会轮转
     * {@code tokenVersion}，浏览器里那个 HttpOnly 的 {@code access_token}
     * 随即失效。此后所有请求（含登录请求）都会带上这个失效 Cookie，
     * 于是永远 401。JS 无法删除 HttpOnly Cookie，所以前端也救不了。</p>
     *
     * <p><b>本列表必须与 {@link SecurityConfig#securityFilterChain} 里的
     * {@code permitAll()} 规则保持一致</b>（见该类 L71-131）。凡是被 Spring Security
     * 判为公开的端点，这里也必须放行，否则失效令牌会把公开浏览页一起打死 ——
     * 首页的航班搜索、机场列表、AI 客服都是匿名可用的，不该因为一个过期的
     * Cookie 就整站白屏。</p>
     */
    private static final Set<String> PUBLIC_PATHS = Set.of(
            // --- 认证类：用户自救的唯一通道 ---
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/refresh",
            "/api/auth/logout",
            "/api/auth/forgot-password",
            "/api/auth/reset-password",
            "/api/auth/send-sms-code",
            "/api/auth/phone-login",
            "/api/auth/setup-admin",
            "/api/auth/oauth",
            "/oauth",
            // --- 航班浏览数据（SecurityConfig L75-87 均 permitAll）---
            "/api/flights/search",
            "/api/flights/airports",
            "/api/flights/destinations",
            "/api/flights/deals",
            "/api/flights/detail",
            "/api/flights/track",
            "/api/flights/search-auto-transit",
            "/api/flights/search-transit-v2",
            "/api/flights/price-calendar",
            // --- 公开客服 / 热门搜索 ---
            "/api/chat",
            "/api/search/popular",
            "/api/search/top-routes",
            // --- 支付网关回调与回跳（浏览器可能没有有效会话）---
            "/api/payment/alipay/notify",
            "/api/payment/alipay/return",
            "/api/payment/wechat/notify",
            "/api/payment/status/by-out-trade-no",
            // --- 探针 / 文档 / 静态资源 ---
            "/actuator/health",
            "/actuator/info",
            "/v3/api-docs",
            "/api/time/current",
            "/error",
            "/favicon.ico",
            "/static",
            "/public"
    );

    /**
     * 判断当前请求是否属于「不需要认证」的公开端点。
     *
     * <p>用前缀匹配而非精确匹配，是为了覆盖 {@code /api/auth/oauth/**}
     * 这类子路径（GitHub / 微信回调）。</p>
     */
    private static boolean isPublicPath(String path) {
        if (path == null) {
            return false;
        }
        for (String publicPath : PUBLIC_PATHS) {
            if (path.equals(publicPath) || path.startsWith(publicPath + "/")) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String token = resolveToken(request);
        boolean publicPath = isPublicPath(request.getRequestURI());
        if (token != null && jwtUtil.validateToken(token)) {
            String publicId = jwtUtil.getPublicIdFromToken(token);

            // Verify the user still exists in the database.
            // Force the routing DataSource to the write (primary) node for the
            // auth lookup so that an empty/out-of-sync read replica cannot
            // cause a valid token to be rejected.
            boolean previousReadOnly = ReadWriteContext.isReadOnly();
            ReadWriteContext.setReadOnly(false);
            com.flight.entity.User userEntity;
            try {
                userEntity = userService.getByPublicId(publicId);
            } finally {
                ReadWriteContext.setReadOnly(previousReadOnly);
            }
            if (userEntity == null) {
                logger.warn("JWT token rejected: publicId " + publicId + " no longer exists in database");
                if (!publicPath) {
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write("{\"code\":401,\"message\":\"身份已失效，请重新登录\"}");
                    return;
                }
                // 公开端点：不建立认证上下文，按匿名请求继续，避免把 login/refresh 拦死。
                filterChain.doFilter(request, response);
                return;
            }

            // Token version check: reject tokens where the version does not
            // match the current version (UUID-based, unpredictable).
            String tokenVer = jwtUtil.getTokenVersionFromToken(token);
            String dbVer = userEntity.getTokenVersion();
            if (dbVer != null && !dbVer.equals(tokenVer)) {
                logger.warn("JWT token rejected: token version mismatch");
                if (!publicPath) {
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write("{\"code\":401,\"message\":\"登录已过期，请重新登录\"}");
                    return;
                }
                // 公开端点（login / refresh / forgot-password …）：失效令牌只代表
                // 「这个旧会话结束了」，不能连重新登录的机会都剥夺 —— 按匿名继续。
                filterChain.doFilter(request, response);
                return;
            }

            String role = userEntity.getRole() != null ? userEntity.getRole() : "USER";
            // SUPER_ADMIN 显式同时持有 ROLE_ADMIN：/api/admin/** 的 requestMatchers 与既有的
            // @PreAuthorize("hasRole('ADMIN')") 全部保持原样即可继续生效。不用 RoleHierarchy ——
            // 它在 requestMatchers 与 method security 上的生效范围不一致，显式双权限更可验证。
            var authorities = "SUPER_ADMIN".equals(role)
                    ? List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"),
                              new SimpleGrantedAuthority("ROLE_ADMIN"))
                    : List.of(new SimpleGrantedAuthority("ROLE_" + role));
            var authentication = new UsernamePasswordAuthenticationToken(
                    userEntity.getId(), null, authorities);
            authentication.setDetails(userEntity.getPublicId());
            SecurityContextHolder.getContext().setAuthentication(authentication);
        }
        filterChain.doFilter(request, response);
    }

    /**
     * Resolves the JWT from the Authorization header or the access_token cookie.
     * Header takes precedence over cookie for backward compatibility.
     *
     * <p>Delegates to {@link CallerTokenResolver} so that any controller needing
     * the caller's raw token (to re-present it downstream) applies exactly the
     * same resolution rules as authentication.</p>
     */
    private String resolveToken(HttpServletRequest request) {
        return CallerTokenResolver.resolve(request);
    }
}
