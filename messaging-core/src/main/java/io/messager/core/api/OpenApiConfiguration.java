package io.messager.core.api;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Global API contract: every /api/v1 operation documents the shared error envelope {code,message}, the X-Request-Id header and
 * the 401/403/429/500 outcomes (plus 404 for resource paths and 400 for bodies), so individual controllers only describe what is
 * specific to them (409, 422, 502, examples).
 */
@Configuration
class OpenApiConfiguration {
    /** Routes that are not called with a user/integration Bearer token. */
    private static final Set<String> NOT_BEARER = Set.of("/oauth/token");
    private static final String[] NOT_BEARER_PREFIXES = {"/api/v1/admin/", "/internal/", "/webhooks/"};
    private static final Set<String> PUBLIC_AUTH = Set.of("/api/v1/dashboard-auth/login", "/api/v1/dashboard-auth/activate", "/api/v1/dashboard-auth/mfa/setup",
        "/api/v1/dashboard-auth/mfa/confirm", "/api/v1/dashboard-auth/mfa/verify", "/api/v1/dashboard-auth/password-reset/request",
        "/api/v1/dashboard-auth/password-reset/confirm", "/api/v1/dashboard-auth/refresh", "/api/v1/dashboard-auth/logout");

    @Bean
    OpenAPI messagingCoreOpenApi() {
        return new OpenAPI()
            .info(new Info().title("messaging-core API").version("v1")
                .description("Multi-tenant messaging gateway. Operational /api/v1 endpoints require a Bearer token (integration, technical or dashboard); /oauth/token uses HTTP Basic client credentials. "
                    + "Errors are always {\"code\",\"message\"}. Every response carries X-Request-Id (send your own UUID to propagate it). List endpoints return arrays and paginate with page/size/sort, reporting totals in X-Total-Count. "
                    + "The API is versioned by path (/api/v1); see docs/API_VERSIONING.md."))
            .components(new Components()
                .addSchemas("ErrorResponse", new ObjectSchema()
                    .addProperty("code", new StringSchema().example("forbidden"))
                    .addProperty("message", new StringSchema().example("operation is not allowed")))
                .addSecuritySchemes("bearerAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT"))
                .addSecuritySchemes("basicClient", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("basic")));
    }

    @Bean
    OpenApiCustomizer standardResponses() {
        return openApi -> {
            // springdoc rebuilds components from scanned models, so shared definitions are (re)registered here.
            if (openApi.getComponents() == null) openApi.setComponents(new Components());
            openApi.getComponents()
                .addSchemas("ErrorResponse", new ObjectSchema()
                    .addProperty("code", new StringSchema().example("forbidden"))
                    .addProperty("message", new StringSchema().example("operation is not allowed")))
                .addSecuritySchemes("bearerAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT"))
                .addSecuritySchemes("basicClient", new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("basic"));
            if (openApi.getPaths() == null) return;
            openApi.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
                if (path.equals("/oauth/token")) { operation.addSecurityItem(new SecurityRequirement().addList("basicClient")); }
                boolean api = path.startsWith("/api/v1/");
                if (!api && !path.equals("/oauth/token")) return;
                boolean bearer = api && !PUBLIC_AUTH.contains(path) && java.util.Arrays.stream(NOT_BEARER_PREFIXES).noneMatch(path::startsWith);
                if (bearer) operation.addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
                if (bearer) { add(operation, "401", "unauthorized", "authentication is required"); add(operation, "403", "forbidden", "operation is not allowed"); }
                if (path.contains("{")) add(operation, "404", "not_found", "resource not found");
                if (operation.getRequestBody() != null) add(operation, "400", "validation_error", "request validation failed");
                add(operation, "429", "rate_limited", "too many requests");
                add(operation, "500", "internal_error", "an unexpected error occurred");
                operation.getResponses().forEach((code, response) -> {
                    response.addHeaderObject("X-Request-Id", new Header().description("Request correlation id (UUID). Send your own X-Request-Id to propagate it.").schema(new StringSchema().format("uuid")));
                    if (code.equals("429")) response.addHeaderObject("Retry-After", new Header().description("Seconds to wait before retrying (at most 30).").schema(new IntegerSchema()));
                    if (code.equals("200") && isList(response))
                        for (String header : new String[] {"X-Total-Count", "X-Page", "X-Page-Size"})
                            response.addHeaderObject(header, new Header().description("Pagination metadata").schema(new IntegerSchema()));
                });
            }));
        };
    }

    private static boolean isList(ApiResponse response) {
        if (response.getContent() == null) return false;
        return response.getContent().values().stream().anyMatch(media -> media.getSchema() instanceof ArraySchema);
    }

    private static void add(Operation operation, String code, String errorCode, String message) {
        if (operation.getResponses().containsKey(code)) return;
        Schema<?> ref = new Schema<>().$ref("#/components/schemas/ErrorResponse");
        MediaType media = new MediaType().schema(ref).addExamples("default", new Example().value(Map.of("code", errorCode, "message", message)));
        operation.getResponses().addApiResponse(code, new ApiResponse().description(errorCode).content(new Content().addMediaType("application/json", media)));
    }
}
