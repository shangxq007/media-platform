package com.example.platform.openapi;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Contact;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.security.SecuritySchemes;
import io.swagger.v3.oas.annotations.servers.Server;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem.HttpMethod;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@OpenAPIDefinition(
        info = @Info(
                title = "Media Platform API",
                version = "v1",
                description = "Media Platform API - Render Pipeline, Prompt Engineering, Cost Control, Monitoring. "
                        + "Web APIs use JWT/Session auth; MCP APIs use API Key/OAuth2 auth.",
                contact = @Contact(name = "Platform Team", email="platform@example.com"),
                license = @io.swagger.v3.oas.annotations.info.License(name = "Apache 2.0", url = "https://www.apache.org/licenses/LICENSE-2.0")
        ),
        servers = {
                @Server(url = "https://api.media-platform.example.com", description = "Production"),
                @Server(url = "https://staging.media-platform.example.com", description = "Staging"),
                @Server(url = "http://localhost:8080", description = "Local Development")
        },
        security = {
                @SecurityRequirement(name = "bearerAuth"),
                @SecurityRequirement(name = "apiKeyAuth")
        }
)
@SecuritySchemes({
        @SecurityScheme(
                name = "bearerAuth",
                type = SecuritySchemeType.HTTP,
                scheme = "bearer",
                bearerFormat = "JWT",
                description = "JWT token for Web API authentication."
        ),
        @SecurityScheme(
                name = "apiKeyAuth",
                type = SecuritySchemeType.APIKEY,
                in = io.swagger.v3.oas.annotations.enums.SecuritySchemeIn.HEADER,
                paramName = "X-API-Key",
                description = "API key for MCP/OpenAPI authentication. Pass in X-API-Key header."
        )
})
public class OpenApiConfiguration {

    @Value("${app.api-versioning.public-default-major:v1}")
    private String defaultApiVersion;

    @Bean
    GroupedOpenApi webApi() {
        return GroupedOpenApi.builder()
                .group("web-api")
                .displayName("Web API (JWT/Session)")
                .pathsToMatch("/api/render-jobs", "/api/render/projects/*/revisions/*/feasibility", "/api/prompts/**", "/api/tenants/**", "/api/artifacts/**")
                .build();
    }

    @Bean
    GroupedOpenApi compositionApi() {
        return GroupedOpenApi.builder()
                .group("composition")
                .displayName("Composition Foundation")
                .pathsToMatch("/api/composition/**")
                .build();
    }


    @Bean
    GroupedOpenApi mcpApi() {
        return GroupedOpenApi.builder()
                .group("mcp-api")
                .displayName("MCP / OpenAPI API (API Key/OAuth2)")
                .pathsToMatch("/api/mcp/**")
                .build();
    }

    @Bean
    GroupedOpenApi publicApiV1() {
        return GroupedOpenApi.builder()
                .group("public-v1")
                .displayName("Public API v1")
                .pathsToMatch("/api/extensions/**", "/api/audit/**")
                .build();
    }

    @Bean
    GroupedOpenApi renderApi() {
        return GroupedOpenApi.builder()
                .group("render")
                .displayName("Render Pipeline")
                .pathsToMatch("/api/render-jobs", "/api/tenants/*/projects/*/render-jobs/**", "/api/artifacts/**")
                .build();
    }

    @Bean
    GroupedOpenApi promptApi() {
        return GroupedOpenApi.builder()
                .group("prompt")
                .displayName("Prompt Engineering")
                .pathsToMatch("/api/prompts/**")
                .build();
    }

    @Bean
    GroupedOpenApi costApi() {
        return GroupedOpenApi.builder()
                .group("cost")
                .displayName("Cost & Entitlement")
                .pathsToMatch("/api/billing/**", "/api/entitlements/**")
                .build();
    }

    @Bean
    GroupedOpenApi monitoringApi() {
        return GroupedOpenApi.builder()
                .group("monitoring")
                .displayName("Monitoring & Feedback")
                .pathsToMatch("/api/audit/**", "/api/feedback/**")
                .build();
    }

    @Bean
    GroupedOpenApi workerApi() {
        return GroupedOpenApi.builder()
                .group("worker")
                .displayName("Remote Worker")
                .pathsToMatch("/api/remote-worker/**")
                .build();
    }

    @Bean
    GroupedOpenApi internalApi() {
        return GroupedOpenApi.builder()
                .group("internal")
                .displayName("Internal")
                .pathsToMatch("/api/internal/**")
                .build();
    }

    @Bean
    GroupedOpenApi actuatorApi() {
        return GroupedOpenApi.builder()
                .group("actuator")
                .displayName("Actuator")
                .pathsToMatch("/actuator/**")
                .build();
    }

    // Springdoc numbers overloaded handler names in discovery order. Preserve the
    // published client method names when unrelated handlers disappear from the full export.
    @Bean
    org.springdoc.core.customizers.OpenApiCustomizer stableOperationIds() {
        return api -> {
            pin(api, "/api/artifact/catalog/overview", HttpMethod.GET, "overview_7");
            pin(api, "/api/audit/compliance/overview", HttpMethod.GET, "overview_6");
            pin(api, "/api/identity/access/overview", HttpMethod.GET, "overview_4");
            pin(api, "/api/observability/overview", HttpMethod.GET, "overview_3");
            pin(api, "/api/policy/governance/overview", HttpMethod.GET, "overview_1");
            pin(api, "/api/outbox/overview", HttpMethod.GET, "overview_2");
            pin(api, "/api/admin/navigation/preview", HttpMethod.POST, "previewNavigation_1");
            pin(api, "/api/render/projects/{projectId}/timeline/revisions/{revisionId}", HttpMethod.GET, "get_3");
            pin(api, "/api/projects/{projectId}/deliveries/{deliveryId}", HttpMethod.GET, "get_4");
            pin(api, "/api/artifacts/{artifactId}", HttpMethod.GET, "get_7");
            pin(api, "/api/configs", HttpMethod.GET, "list_10");
            pin(api, "/api/datasources", HttpMethod.GET, "list_17");
            pin(api, "/api/projects/{projectId}/deliveries", HttpMethod.GET, "list_9");
            pin(api, "/api/render/projects/{projectId}/timeline/branches", HttpMethod.GET, "list_8");
            pin(api, "/api/render/projects/{projectId}/timeline/revisions", HttpMethod.GET, "list_14");
            pin(api, "/api/secrets/resolve", HttpMethod.GET, "resolve_1");
            pin(api, "/api/tenants/{tenantId}/projects/{projectId}/render-jobs", HttpMethod.GET, "list_12");
            pin(api, "/api/tenants/{tenantId}/projects/{projectId}/render-jobs/{renderJobId}/artifacts", HttpMethod.GET, "list_13");
            pin(api, "/api/tenants/{tenant}/projects/{project}/surface-scenes", HttpMethod.GET, "list_11");
            pin(api, "/api/analytics/nlq/preview", HttpMethod.POST, "preview_11");
            pin(api, "/api/audit/compliance/records", HttpMethod.POST, "create_10");
            pin(api, "/api/incremental-render/plans", HttpMethod.POST, "submit_5");
            pin(api, "/api/notifications/events", HttpMethod.POST, "publish_3");
            pin(api, "/api/projects/{projectId}/cover-images", HttpMethod.POST, "submit_3");
            pin(api, "/api/projects/{projectId}/deliveries", HttpMethod.POST, "create_8");
            pin(api, "/api/render/projects/{projectId}/timeline/branches", HttpMethod.POST, "create_6");
            pin(api, "/api/render/projects/{projectId}/timeline/revisions/{revisionId}/portrait-composition-plan", HttpMethod.POST, "preview_10");
            pin(api, "/api/render/projects/{projectId}/timeline/revisions/{revisionId}/temporal-hold-plan", HttpMethod.POST, "preview_9");
            pin(api, "/api/render/projects/{projectId}/timeline/revisions/{revisionId}/transition-composition-plan", HttpMethod.POST, "preview_8");
            pin(api, "/api/tenants/{tenantId}/projects/{projectId}/alignment-operations/create/apply", HttpMethod.POST, "apply_4");
            pin(api, "/api/tenants/{tenantId}/projects/{projectId}/alignment-operations/create/preview", HttpMethod.POST, "preview_7");
        };
    }

    private static void pin(OpenAPI api, String path, HttpMethod method, String id) {
        var item = api.getPaths().get(path);
        if (item == null) return;
        var operation = item.readOperationsMap().get(method);
        if (operation != null) operation.setOperationId(id);
    }

    @Bean
    OpenAPI platformOpenApi() {
        return new OpenAPI()
                .info(new io.swagger.v3.oas.models.info.Info()
                        .title("Media Platform API")
                        .version(defaultApiVersion)
                        .description("Media Platform - Render Pipeline, Prompt Engineering, Cost Control, Monitoring & Feedback. "
                                + "Web APIs (JWT) at /api/render-jobs, /api/prompts; MCP APIs (API Key) at /api/mcp/*")
                        .contact(new io.swagger.v3.oas.models.info.Contact()
                                .name("Platform Team")
                                .email("platform@example.com"))
                        .license(new io.swagger.v3.oas.models.info.License().name("Apache 2.0").url("https://www.apache.org/licenses/LICENSE-2.0")));
    }
}
