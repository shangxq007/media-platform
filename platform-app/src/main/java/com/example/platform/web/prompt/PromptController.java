package com.example.platform.web.prompt;

import com.example.platform.identity.app.IdentityAccessService;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.TenantContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.HandlerMethod;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import org.springframework.web.server.ResponseStatusException;
import com.example.platform.prompt.app.PromptTemplateService;
import com.example.platform.prompt.app.PromptSafetyPolicyService;
import com.example.platform.prompt.app.PromptSafetyPolicyService.SafetyPolicyResult;
import com.example.platform.prompt.domain.*;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.web.CallerContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController("multiPathPromptController")
@RequestMapping("/api")
@Tag(name = "Prompt API", description = "Prompt 模板接口 — Web 端使用 JWT 鉴权，MCP 端使用 API Key 鉴权")
public class PromptController {

    private static final Logger log = LoggerFactory.getLogger(PromptController.class);

    private final PromptTemplateService templateService;
    private final PromptSafetyPolicyService safetyPolicyService;
    private final IdentityAccessService identityAccessService;
    private final AuditPort auditPort;
    private final CanonicalActorResolver actors;

    public PromptController(PromptTemplateService templateService,
                             PromptSafetyPolicyService safetyPolicyService,
                             IdentityAccessService identityAccessService,
                             AuditPort auditPort, CanonicalActorResolver actors) {
        this.actors = actors;
        this.templateService = templateService;
        this.safetyPolicyService = safetyPolicyService;
        this.identityAccessService = identityAccessService;
        this.auditPort = auditPort;
    }

    @PostMapping("/mcp/prompts/templates")
    @ResponseStatus(HttpStatus.CREATED)
    @ApiResponse(responseCode = "200", description = "保留原契约的成功响应解码结构，当前创建成功只返回 201",
            content = @Content(mediaType = "*/*", schema = @Schema(implementation = PromptTemplate.class)))
    @ApiResponse(responseCode = "201", description = "模板已创建",
            content = @Content(mediaType = "*/*", schema = @Schema(implementation = PromptTemplate.class)))
    @Operation(operationId = "createTemplate_1", summary = "创建 Prompt 模板",
            description = "需登录身份和同一主体、租户的 X-API-Key。分类可省略，也可为 null、空串或空白。归属取自认证主体。")
    public ResponseEntity<PromptTemplate> createMcpTemplate(
            @RequestBody CreateTemplateRequest request, HttpServletRequest httpReq) {
        return create(request, httpReq);
    }

    @PostMapping("/prompts/templates")
    @ResponseStatus(HttpStatus.CREATED)
    @ApiResponse(responseCode = "200", description = "保留原契约的成功响应解码结构，当前创建成功只返回 201",
            content = @Content(mediaType = "*/*", schema = @Schema(implementation = PromptTemplate.class)))
    @ApiResponse(responseCode = "201", description = "模板已创建",
            content = @Content(mediaType = "*/*", schema = @Schema(implementation = PromptTemplate.class)))
    @Operation(operationId = "createTemplate", summary = "创建 Prompt 模板",
            description = "Web 使用登录身份。名称和分类均须非空且不能全为空白，归属取自认证主体。")
    public ResponseEntity<PromptTemplate> createTemplate(
            @RequestBody WebCreateTemplateRequest request, HttpServletRequest httpReq) {
        return create(new CreateTemplateRequest(request.name(), request.description(), request.category(),
                request.tags(), request.owner(), request.schemaVersion()), httpReq);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail invalidCreation(HttpMessageNotReadableException failure, HandlerMethod handler) {
        if (!List.of("createTemplate", "createMcpTemplate").contains(handler.getMethod().getName())) {
            throw failure;
        }
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid template request");
    }

    private ResponseEntity<PromptTemplate> create(CreateTemplateRequest request, HttpServletRequest httpReq) {
        CallerContext ctx = buildCallerContext(httpReq);
        validateTemplateRequest(request, ctx);
        if (ctx.userId() == null || ctx.userId().isBlank() || "anonymous".equals(ctx.userId())
                || ctx.tenantId() == null || ctx.tenantId().isBlank())
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, "Authenticated template owner required");
        if (ctx.isMcp()) verifiedActor(httpReq);
        String owner = ctx.userId();
        PromptTemplate template = templateService.createTemplate(
                request.name(), request.description(), request.category(),
                request.tags(), owner, request.schemaVersion());
        auditPromptAction("PROMPT_TEMPLATE_CREATED", template.templateId(), ctx);
        return ResponseEntity.status(201).body(template);
    }

    @GetMapping("/mcp/prompts/templates")
    @Operation(operationId = "listTemplates_1", summary = "列出 Prompt 模板", description = "MCP 端使用 X-API-Key")
    public ResponseEntity<List<PromptTemplate>> listTemplates(
            @RequestParam(required = false) String status,
            HttpServletRequest httpReq) {
        CallerContext ctx = buildCallerContext(httpReq);
        if (status != null) {
            return ResponseEntity.ok(templateService.listTemplatesByStatus(
                    PromptTemplateStatus.valueOf(status.toUpperCase())));
        }
        return ResponseEntity.ok(templateService.listTemplates());
    }

    @GetMapping("/mcp/prompts/templates/{templateId}")
    @Operation(summary = "获取 Prompt 模板", description = "MCP 端使用 X-API-Key")
    public ResponseEntity<PromptTemplate> getTemplate(
            @PathVariable String templateId,
            HttpServletRequest httpReq) {
        return ResponseEntity.ok(templateService.getTemplate(templateId));
    }

    @PostMapping("/mcp/prompts/templates/{templateId}/render")
    @Operation(summary = "渲染 Prompt", description = "MCP 端使用 X-API-Key")
    public ResponseEntity<PromptRenderResult> renderPrompt(
            @PathVariable String templateId,
            @RequestBody RenderPromptRequest request,
            HttpServletRequest httpReq) {
        CallerContext ctx = buildCallerContext(httpReq);
        validateRenderRequest(request, ctx);
        PromptRenderResult result = templateService.render(
                templateId, null, request.variables(), false);
        return ResponseEntity.ok(result);
    }

    @PostMapping("/mcp/prompts/templates/{templateId}/validate")
    @Operation(summary = "校验 Prompt 安全性", description = "MCP 端使用 X-API-Key")
    public ResponseEntity<SafetyPolicyResult> validatePrompt(
            @PathVariable String templateId,
            HttpServletRequest httpReq) {
        CanonicalActor actor = verifiedActor(httpReq);
        return ResponseEntity.ok(templateService.evaluateCurrentContent(
                templateId, actor.tenantId(), actor.actorId(), safetyPolicyService));
    }

    private CanonicalActor verifiedActor(HttpServletRequest request) {
        CanonicalActor actor = actors.resolveCurrentActor()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        String tenant = TenantContext.get();
        String key = request.getHeader("X-API-Key");
        if (actor.actorId().isBlank() || actor.tenantId() == null || actor.tenantId().isBlank()
                || (tenant != null && !tenant.equals(actor.tenantId()))
                || (key != null && (!actor.actorId().equals(identityAccessService.principalOf(key))
                        || !actor.tenantId().equals(identityAccessService.tenantIdOf(key))))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Inconsistent prompt identity");
        }
        return actor;
    }

    private CallerContext buildCallerContext(HttpServletRequest req) {
        String path = req.getRequestURI();
        String source = path.startsWith("/api/mcp/") ? CallerContext.SOURCE_MCP : CallerContext.SOURCE_WEB;
        String authType = source.equals(CallerContext.SOURCE_MCP) ? CallerContext.AUTH_API_KEY : CallerContext.AUTH_JWT;
        String userId = getUserId(req, source);
        String tenantId = getTenantId(req, source);
        String traceId = MDC.get("traceId");
        return new CallerContext(source, userId, tenantId, authType, traceId);
    }

    private String getUserId(HttpServletRequest req, String source) {
        if (CallerContext.SOURCE_MCP.equals(source)) {
            String apiKey = req.getHeader("X-API-Key");
            if (apiKey != null) {
                String principal = identityAccessService.principalOf(apiKey);
                if (principal != null) return principal;
            }
            return "anonymous";
        }
        Object subject = req.getAttribute("jwt.subject");
        return subject != null ? subject.toString() : "anonymous";
    }

    private String getTenantId(HttpServletRequest req, String source) {
        if (CallerContext.SOURCE_MCP.equals(source)) {
            String apiKey = req.getHeader("X-API-Key");
            if (apiKey != null) {
                String tenantId = identityAccessService.tenantIdOf(apiKey);
                if (tenantId != null) return tenantId;
            }
            return null;
        }
        Object tenantId = req.getAttribute("jwt.tenantId");
        return tenantId != null ? tenantId.toString() : null;
    }

    private void validateTemplateRequest(CreateTemplateRequest request, CallerContext ctx) {
        if (request.name() == null || request.name().isBlank()) {
            throw new IllegalArgumentException("模板名称不能为空");
        }
        if (request.tags() != null && request.tags().stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalArgumentException("标签不能为 null");
        }
        if (ctx.isWeb()) {
            if (request.category() == null || request.category().isBlank()) {
                throw new IllegalArgumentException("Web 请求必须指定 category");
            }
        }
    }

    private void validateRenderRequest(RenderPromptRequest request, CallerContext ctx) {
        if (request.variables() == null) {
            throw new IllegalArgumentException("variables 不能为 null");
        }
        if (ctx.isMcp() && request.variables().size() > 100) {
            throw new IllegalArgumentException("MCP 请求 variables 数量不能超过 100");
        }
    }

    private void auditPromptAction(String action, String templateId, CallerContext ctx) {
        try {
            auditPort.record(
                    ctx.userId() != null ? ctx.userId() : "anonymous",
                    action,
                    "PROMPT",
                    "prompt_template",
                    templateId,
                    Map.of(
                            "source", ctx.source(),
                            "authType", ctx.authType(),
                            "tenantId", ctx.tenantId() != null ? ctx.tenantId() : "unknown",
                            "traceId", ctx.traceId() != null ? ctx.traceId() : "none"
                    )
            );
        } catch (Exception e) {
            log.warn("Audit logging failed: {}", e.getMessage());
        }
    }

    // Scope strict JSON text decoding to these inputs. Numeric values must not become names or tags.
    public static final class TemplateText extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.hasToken(JsonToken.VALUE_STRING)) return parser.getString();
            return context.reportInputMismatch(this, "Expected template text");
        }
    }

    public record CreateTemplateRequest(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = ".*\\S.*")
            @JsonDeserialize(using = TemplateText.class) String name,
            String description,
            @Schema(types = {"string", "null"}, description = "MCP 可省略分类")
            @JsonDeserialize(using = TemplateText.class) String category,
            @JsonDeserialize(contentUsing = TemplateText.class) List<String> tags,
            String owner, String schemaVersion) {}

    public record WebCreateTemplateRequest(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = ".*\\S.*")
            @JsonDeserialize(using = TemplateText.class) String name,
            String description,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = ".*\\S.*")
            @JsonDeserialize(using = TemplateText.class) String category,
            @JsonDeserialize(contentUsing = TemplateText.class) List<String> tags,
            String owner, String schemaVersion) {}
    public record RenderPromptRequest(Map<String, Object> variables) {
        public RenderPromptRequest {
            if (variables == null) {
                variables = Map.of();
            }
        }
    }
}
