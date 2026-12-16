package com.flight.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.tags.Tag;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Map;

/**
 * OpenAPI 3.0 Configuration for Flight Booking System V8.9
 *
 * Features:
 * - JWT Bearer authentication
 * - Enhanced API documentation
 * - Error response schemas
 * - Custom tags
 * - Request/Response examples
 */
@Configuration
public class OpenApiConfig {

    private static final int EXAMPLE_ERROR_CODE = 400;
    private static final int EXAMPLE_SUCCESS_CODE = 200;
    private static final int EXAMPLE_PAGE_SIZE = 10;

    @Bean
    public OpenAPI flightBookingOpenAPI() {
        final String securitySchemeName = "bearerAuth";
        final String apiKeySchemeName = "apiKeyAuth";

        return new OpenAPI()
                .info(buildInfo())
                .tags(buildTags())
                .addSecurityItem(new SecurityRequirement().addList(securitySchemeName))
                .addSecurityItem(new SecurityRequirement().addList(apiKeySchemeName))
                .components(buildComponents(securitySchemeName, apiKeySchemeName));
    }

    private Info buildInfo() {
        return new Info()
                .title("Flight Booking System API")
                .version("8.9.0")
                .description("""
                        ## 航班预订系统 API 文档

                        ### 认证方式
                        - **JWT Bearer Token**: 用于大多数 API 调用
                        - **API Key**: 用于服务端间调用

                        ### 认证流程
                        1. 调用 `/api/auth/login` 获取 JWT Token
                        2. 在请求头中添加 `Authorization: Bearer <token>`
                        3. Token 有效期为 24 小时

                        ### 通用错误码
                        | 状态码 | 说明 |
                        |--------|------|
                        | 200 | 成功 |
                        | 400 | 请求参数错误 |
                        | 401 | 未认证或 Token 过期 |
                        | 403 | 无权限访问 |
                        | 404 | 资源不存在 |
                        | 429 | 请求过于频繁 |
                        | 500 | 服务器内部错误 |

                        ### 限流策略
                        | 端点类型 | 限制 |
                        |----------|------|
                        | 通用 API | 100 req/s |
                        | AI 服务 | 10 req/s |
                        | 登录/注册 | 30 req/min |
                        """)
                .contact(new Contact()
                        .name("Flight Booking Team")
                        .email("support@example.com")
                        .url("https://flight-booking.com"))
                .license(new License()
                        .name("MIT License")
                        .url("https://opensource.org/licenses/MIT"));
    }

    private List<Tag> buildTags() {
        return List.of(
                new Tag().name("认证").description("用户注册、登录、OAuth 认证"),
                new Tag().name("用户").description("用户信息管理"),
                new Tag().name("航班").description("航班搜索和查询"),
                new Tag().name("订单").description("订单创建、支付、退款"),
                new Tag().name("支付").description("支付相关操作"),
                new Tag().name("搜索").description("高级搜索功能"),
                new Tag().name("管理").description("后台管理功能"),
                new Tag().name("通知").description("通知和消息推送"),
                new Tag().name("AI").description("AI 智能助手服务")
        );
    }

    private Components buildComponents(String securitySchemeName, String apiKeySchemeName) {
        Components components = new Components();
        addSecuritySchemes(components, securitySchemeName, apiKeySchemeName);
        addCommonSchemas(components);
        addCommonResponses(components);
        return components;
    }

    private void addSecuritySchemes(Components components, String securitySchemeName, String apiKeySchemeName) {
        components.addSecuritySchemes(securitySchemeName,
                new SecurityScheme()
                        .name(securitySchemeName)
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("JWT Bearer Token 认证。在登录后获取 Token，格式: `Bearer <token>`"));
        components.addSecuritySchemes(apiKeySchemeName,
                new SecurityScheme()
                        .name(apiKeySchemeName)
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.HEADER)
                        .description("API Key 认证，用于服务端间调用"));
    }

    private void addCommonSchemas(Components components) {
        components.addSchemas("ErrorResponse",
                new Schema<>()
                        .type("object")
                        .description("错误响应")
                        .properties(Map.of(
                                "result", new Schema<>().$ref("#/components/schemas/ApiResult"),
                                "message", new Schema<>().type("string").example("FAILED"),
                                "code", new Schema<>().type("integer").example(EXAMPLE_ERROR_CODE)
                        )));
        components.addSchemas("ApiResult",
                new Schema<>()
                        .type("object")
                        .properties(Map.of(
                                "success", new Schema<>().type("boolean").example(true),
                                "message", new Schema<>().type("string").example("操作成功"),
                                "code", new Schema<>().type("integer").example(EXAMPLE_SUCCESS_CODE),
                                "data", new Schema<>().type("object").description("响应数据")
                        )));
        components.addSchemas("PageResult",
                new Schema<>()
                        .type("object")
                        .properties(Map.of(
                                "total", new Schema<>().type("long").example(100),
                                "pageNum", new Schema<>().type("integer").example(1),
                                "pageSize", new Schema<>().type("integer").example(EXAMPLE_PAGE_SIZE),
                                "list", new Schema<>().type("array").items(new Schema<>().type("object"))
                        )));
    }

    private void addCommonResponses(Components components) {
        components.addResponses("UnauthorizedError",
                new ApiResponse()
                        .description("未认证或 Token 过期")
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/ErrorResponse")))));
        components.addResponses("ForbiddenError",
                new ApiResponse()
                        .description("无权限访问")
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/ErrorResponse")))));
        components.addResponses("NotFoundError",
                new ApiResponse()
                        .description("资源不存在")
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/ErrorResponse")))));
        components.addResponses("RateLimitError",
                new ApiResponse()
                        .description("请求过于频繁")
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/ErrorResponse")))));
        components.addResponses("ServerError",
                new ApiResponse()
                        .description("服务器内部错误")
                        .content(new Content().addMediaType("application/json",
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/ErrorResponse")))));
    }

    /**
     * Global operation customizer to add common parameters and responses
     */
    @Bean
    public OperationCustomizer operationCustomizer() {
        return (operation, handlerMethod) -> {
            // Add request ID header parameter
            operation.addParametersItem(
                    new Parameter()
                            .name("X-Request-ID")
                            .description("请求唯一标识，用于追踪")
                            .in("header")
                            .schema(new Schema<>().type("string").example("uuid-v4"))
            );

            // Add common error responses
            ApiResponses responses = operation.getResponses();
            if (responses != null) {
                // Ensure common error responses are available
                if (!responses.containsKey("401")) {
                    responses.addApiResponse("401", new ApiResponse()
                            .description("未认证或 Token 过期")
                            .content(new Content().addMediaType("application/json",
                                    new MediaType().schema(new Schema<>().$ref("#/components/schemas/ErrorResponse")))));
                }
                if (!responses.containsKey("429")) {
                    responses.addApiResponse("429", new ApiResponse()
                            .description("请求过于频繁，触发限流")
                            .content(new Content().addMediaType("application/json",
                                    new MediaType().schema(new Schema<>().$ref("#/components/schemas/ErrorResponse")))));
                }
            }

            return operation;
        };
    }
}