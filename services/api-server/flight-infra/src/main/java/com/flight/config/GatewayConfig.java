package com.flight.config;

/**
 * API 网关配置（架构规划文档）。
 *
 * <h2>当前状态：规划阶段</h2>
 * 本项目当前使用 Docker Compose 部署，前后端直连（frontend:3000 -> backend:8080）。
 * 网关层尚未引入，以下为 V8.x 后续迭代的网关实施方案。
 *
 * <h2>方案对比</h2>
 * <table border="1">
 *   <tr><th>方案</th><th>Spring Cloud Gateway</th><th>Kong / APISIX</th></tr>
 *   <tr>
 *     <td>适用场景</td>
 *     <td>Spring 技术栈统一、中小规模</td>
 *     <td>大型分布式、多语言混合、需要插件市场</td>
 *   </tr>
 *   <tr>
 *     <td>性能</td>
 *     <td>基于 WebFlux/Netty，性能优秀</td>
 *     <td>基于 Nginx/OpenResty，性能极佳</td>
 *   </tr>
 *   <tr>
 *     <td>运维复杂度</td>
 *     <td>低（与后端同一生态）</td>
 *     <td>中（需要独立部署和运维）</td>
 *   </tr>
 *   <tr>
 *     <td>动态路由</td>
 *     <td>支持（需配合配置中心）</td>
 *     <td>原生支持 Admin API 动态管理</td>
 *   </tr>
 *   <tr>
 *     <td>限流/鉴权</td>
 *     <td>内置 + Resilience4j</td>
 *     <td>丰富插件生态</td>
 *   </tr>
 *   <tr>
 *     <td>推荐指数</td>
 *     <td>推荐（与现有技术栈一致）</td>
 *     <td>高流量场景推荐</td>
 *   </tr>
 * </table>
 *
 * <h2>推荐方案：Spring Cloud Gateway</h2>
 * 理由：
 * <ol>
 *   <li>与 Spring Boot 3.2.5 生态完全兼容</li>
 *   <li>可复用现有的 Resilience4j 熔断/限流配置</li>
 *   <li>可利用现有的 Jaeger 分布式追踪</li>
 *   <li>零额外运维成本（与后端同一容器编排）</li>
 * </ol>
 *
 * <h2>路由规则建议</h2>
 * <pre>
 *   # 前端静态资源
 *   /                 -> frontend:80      (Vite/Vue SPA)
 *   /assets/**        -> frontend:80
 *
 *   # 后端 REST API
 *   /api/**           -> backend:8080     (Spring Boot)
 *   /actuator/**      -> backend:8080     (仅内网可访问)
 *
 *   # AI 服务（WebSocket + REST）
 *   /ws/**            -> ai-service:8000  (FastAPI WebSocket)
 *   /ai/**            -> ai-service:8000  (FastAPI REST)
 *
 *   # 管理界面
 *   /grafana          -> grafana:3000     (监控面板)
 *   /rabbitmq         -> rabbitmq:15672   (消息队列管理)
 *   /jaeger           -> jaeger:16686     (链路追踪)
 * </pre>
 *
 * <h2>实施步骤（后续迭代）</h2>
 * <ol>
 *   <li>添加依赖：spring-cloud-starter-gateway</li>
 *   <li>创建 GatewayApplication（独立进程或共置）</li>
 *   <li>配置路由规则（YAML 或 Java Config）</li>
 *   <li>集成 JWT 鉴权过滤器</li>
 *   <li>集成限流过滤器（RequestRateLimiter）</li>
 *   <li>集成 CORS 全局配置</li>
 * </ol>
 *
 * <h2>示例配置（Spring Cloud Gateway YAML）</h2>
 * <pre>{@code
 * spring:
 *   cloud:
 *     gateway:
 *       routes:
 *         - id: frontend
 *           uri: http://frontend:80
 *           predicates:
 *             - Path=/
 *         - id: api-backend
 *           uri: http://backend:8080
 *           predicates:
 *             - Path=/api/**
 *           filters:
 *             - StripPrefix=0
 *         - id: ai-websocket
 *           uri: http://ai-service:8000
 *           predicates:
 *             - Path=/ws/**
 * }</pre>
 *
 * @see <a href="https://spring.io/projects/spring-cloud-gateway">Spring Cloud Gateway</a>
 * @see <a href="https://konghq.com/kong">Kong API Gateway</a>
 */
// @Configuration — 取消注释后激活（需添加 spring-cloud-starter-gateway 依赖）
// public class GatewayConfig {
//     // 路由定义见上方文档
// }
public final class GatewayConfig {
    private GatewayConfig() {
        // 工具类，禁止实例化
    }
}
