package com.example.platform.web;

import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.app.WorkspaceService;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.policy.featureflag.FeatureFlagService;
import com.example.platform.policy.featureflag.FeatureFlagAuditService;

import com.example.platform.policy.featureflag.domain.*;
import com.example.platform.shared.web.ConfigurableErrorCode;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.shared.web.PlatformException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import jakarta.servlet.http.HttpServletRequest;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class FeatureFlagController {

    private static final Logger log = LoggerFactory.getLogger(FeatureFlagController.class);

    private final FeatureFlagService featureFlagService;
    private final FeatureFlagAuditService auditService;
    private final CanonicalActorResolver actors;
    private final WorkspaceService workspaces;

    public FeatureFlagController(FeatureFlagService featureFlagService, FeatureFlagAuditService auditService,
                                 CanonicalActorResolver actors, WorkspaceService workspaces) {
        this.featureFlagService = featureFlagService;
        this.auditService = auditService;
        this.actors = actors;
        this.workspaces = workspaces;
    }

    private CanonicalActor currentMember() {
        var member = actors.resolveCurrentActor().orElseThrow(() ->
                new PlatformException(CommonErrorCode.AUTHENTICATION_REQUIRED, "Authentication required"));
        if (member.actorType() != ActorType.USER || member.accountId() == null || member.accountId().isBlank()
                || member.tenantId() == null || member.tenantId().isBlank()
                || !member.tenantId().equals(TenantContext.get())) {
            throw forbidden("Active tenant membership required");
        }
        return member;
    }

    // Definitions and rules apply across tenants. A tenant role alone cannot administer them.
    private CanonicalActor administrator(HttpServletRequest request) {
        var member = currentMember();
        if (!member.roles().contains("ADMIN")
                || !Boolean.TRUE.equals(request.getAttribute("identity.platformAdministrator"))
                || !member.accountId().equals(request.getAttribute("identity.accountId"))) {
            throw forbidden("Platform administration required");
        }
        return member;
    }

    @PostMapping("/admin/feature-flags")
    public ResponseEntity<FeatureFlagDefinition> createFlag(@Valid @RequestBody CreateFlagRequest request, HttpServletRequest http) {
        var actor = administrator(http);
        FeatureFlagDefinition definition = new FeatureFlagDefinition(
                request.flagKey(), request.name(), request.description(),
                request.flagType(), request.defaultValue(),
                request.variants() != null ? request.variants() : List.of(),
                request.targetingRules() != null ? request.targetingRules() : List.of(),
                request.enabled() != null ? request.enabled() : true,
                request.owner(), request.tags() != null ? request.tags() : List.of(),
                Instant.now(), Instant.now(), false
        );
        FeatureFlagDefinition created = featureFlagService.createFlag(definition);
        auditService.auditFlagCreated(created, actor.actorId());
        log.info("FeatureFlagController: created flag '{}'", created.flagKey());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/admin/feature-flags")
    public ResponseEntity<List<FeatureFlagDefinition>> listFlags(HttpServletRequest http) {
        administrator(http);
        return ResponseEntity.ok(featureFlagService.listFlags());
    }

    @GetMapping("/admin/feature-flags/{flagKey}")
    public ResponseEntity<FeatureFlagDefinition> getFlag(@PathVariable String flagKey, HttpServletRequest http) {
        administrator(http);
        return featureFlagService.getFlag(flagKey)
                .map(ResponseEntity::ok)
                .orElseThrow(() -> notFound(flagKey));
    }

    @PutMapping("/admin/feature-flags/{flagKey}")
    public ResponseEntity<FeatureFlagDefinition> updateFlag(
            @PathVariable String flagKey,
            @Valid @RequestBody CreateFlagRequest request, HttpServletRequest http) {
        var actor = administrator(http);
        FeatureFlagDefinition existing = featureFlagService.getFlag(flagKey)
                .orElseThrow(() -> notFound(flagKey));
        FeatureFlagDefinition updated = featureFlagService.updateFlag(flagKey, new FeatureFlagDefinition(
                flagKey, request.name(), request.description(),
                request.flagType(), request.defaultValue(),
                request.variants() != null ? request.variants() : List.of(),
                request.targetingRules() != null ? request.targetingRules() : List.of(),
                request.enabled() != null ? request.enabled() : existing.enabled(),
                request.owner(), request.tags() != null ? request.tags() : List.of(),
                existing.createdAt(), Instant.now(), existing.archived()
        ));
        auditService.auditFlagUpdated(flagKey, existing, updated, actor.actorId());
        return ResponseEntity.ok(updated);
    }

    @PostMapping("/admin/feature-flags/{flagKey}/archive")
    public ResponseEntity<FeatureFlagDefinition> archiveFlag(@PathVariable String flagKey, HttpServletRequest http) {
        var actor = administrator(http);
        FeatureFlagDefinition archived = featureFlagService.archiveFlag(flagKey);
        auditService.auditFlagArchived(flagKey, actor.actorId());
        return ResponseEntity.ok(archived);
    }

    @PostMapping("/admin/feature-flags/{flagKey}/enable")
    public ResponseEntity<FeatureFlagDefinition> enableFlag(@PathVariable String flagKey, HttpServletRequest http) {
        var actor = administrator(http);
        FeatureFlagDefinition enabled = featureFlagService.enableFlag(flagKey);
        auditService.auditFlagEnabled(flagKey, actor.actorId());
        return ResponseEntity.ok(enabled);
    }

    @PostMapping("/admin/feature-flags/{flagKey}/disable")
    public ResponseEntity<FeatureFlagDefinition> disableFlag(@PathVariable String flagKey, HttpServletRequest http) {
        var actor = administrator(http);
        FeatureFlagDefinition disabled = featureFlagService.disableFlag(flagKey);
        auditService.auditFlagDisabled(flagKey, actor.actorId());
        return ResponseEntity.ok(disabled);
    }

    @PostMapping("/admin/feature-flags/{flagKey}/rules")
    public ResponseEntity<Map<String, Object>> addRule(
            @PathVariable String flagKey,
            @RequestBody FeatureFlagTargetingRule rule, HttpServletRequest http) {
        var actor = administrator(http);
        if (rule.ruleId() == null) {
            throw new PlatformException(
                    new ConfigurableErrorCode("FF-400-001", 400701,
                            Map.of("en", "Rule ID is required", "zh", "规则ID是必需的"),
                            "feature-flag", 400),
                    "Rule ID is required",
                    Map.of("flagKey", flagKey), "en");
        }
        var stored = featureFlagService.addTargetingRule(flagKey, rule);
        auditService.auditRuleCreated(flagKey, stored, actor.actorId());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Map.of("status", "created", "flagKey", flagKey, "ruleId", rule.ruleId()));
    }

    @GetMapping("/admin/feature-flags/{flagKey}/evaluations")
    public ResponseEntity<List<FeatureFlagAuditService.FeatureFlagAuditEvent>> getFlagEvaluations(
            @PathVariable String flagKey,
            @RequestParam(defaultValue = "50") int limit, HttpServletRequest http) {
        var actor = administrator(http);
        return ResponseEntity.ok(auditService.recentForTenant(flagKey, actor.tenantId(), limit));
    }

    @GetMapping("/me/feature-flags")
    public List<Evaluation> getMyFlags(HttpServletRequest request) {
        var context = currentContext(request);
        var requests = featureFlagService.getFlagsForContext(context).stream()
                .map(flag -> new FeatureFlagEvaluationRequest(flag.flagKey(), context, false))
                .toList();
        return evaluateAll(requests, context);
    }

    @PostMapping("/feature-flags/evaluate")
    public Evaluation evaluateFlag(@RequestBody FeatureFlagEvaluationRequest request, HttpServletRequest http) {
        var context = currentContext(http);
        try {
            var result = featureFlagService.evaluate(scoped(request, context));
            return recordDecision(result, context);
        } catch (RuntimeException e) {
            if (request.flagKey() != null && !request.flagKey().isBlank()) {
                auditService.auditEvaluationFailed(request.flagKey(), "FF-EVAL-001",
                        "Evaluation rejected", context.userId());
            }
            throw e;
        }
    }

    @PostMapping("/feature-flags/batch-evaluate")
    public List<Evaluation> batchEvaluate(@RequestBody List<FeatureFlagEvaluationRequest> requests,
                                          HttpServletRequest http) {
        var context = currentContext(http);
        // Check the complete batch before evaluating or recording any of its items.
        return evaluateAll(requests.stream().map(r -> scoped(r, context)).toList(), context);
    }

    private List<Evaluation> evaluateAll(List<FeatureFlagEvaluationRequest> requests, FeatureFlagContext context) {
        return featureFlagService.evaluateBatch(requests).stream().map(r -> recordDecision(r, context)).toList();
    }

    public record Evaluation(Decision decision) {}
    public record Decision(String flagKey, boolean enabled, String variant, String reasonCode, Instant evaluatedAt) {}

    private Evaluation recordDecision(FeatureFlagEvaluationResult result, FeatureFlagContext context) {
        var d = result.decision();
        auditService.auditEvaluated(d, context.userId());
        return new Evaluation(new Decision(d.flagKey(), d.enabled(), d.variant(), d.reasonCode(), d.evaluatedAt()));
    }

    private FeatureFlagContext currentContext(HttpServletRequest request) {
        var actor = currentMember();
        String workspaceId = request.getHeader("X-Workspace-Id");
        if (workspaceId != null && !workspaceId.isBlank()) {
            var membership = workspaces.currentMembership(workspaceId);
            if (!actor.tenantId().equals(membership.tenantId()) || !actor.actorId().equals(membership.userId())) {
                throw forbidden("Workspace membership mismatch");
            }
            workspaceId = membership.id();
        } else {
            workspaceId = null;
        }
        return new FeatureFlagContext(actor.tenantId(), workspaceId, actor.actorId(),
                List.copyOf(actor.roles()), List.of(), null, "server", null, null, null, Map.of());
    }

    private static FeatureFlagEvaluationRequest scoped(FeatureFlagEvaluationRequest request, FeatureFlagContext context) {
        if (request == null || request.flagKey() == null || request.flagKey().isBlank()) {
            throw new PlatformException(CommonErrorCode.INVALID_REQUEST, "Flag key required");
        }
        var supplied = request.context();
        if (supplied != null) {
            if (supplied.tenantId() != null && !supplied.tenantId().equals(context.tenantId())) {
                throw forbidden("Tenant scope does not match authenticated identity");
            }
            if (supplied.userId() != null && !supplied.userId().equals(context.userId())) {
                throw forbidden("User scope does not match authenticated identity");
            }
            if (supplied.workspaceId() != null && !supplied.workspaceId().isBlank()
                    && !supplied.workspaceId().equals(context.workspaceId())) {
                throw forbidden("Workspace scope must match the server-selected workspace");
            }
        }
        return new FeatureFlagEvaluationRequest(request.flagKey(), context, request.defaultValue());
    }

    private static PlatformException forbidden(String message) {
        return new PlatformException(new ConfigurableErrorCode("SECURITY-403-001", 403001,
                Map.of("en", "Forbidden", "zh", "无权访问"), "security", 403),
                message, Map.of(), "en");
    }

    private PlatformException notFound(String flagKey) {
        return new PlatformException(
                new ConfigurableErrorCode("FF-404-001", 404701,
                        Map.of("en", "Feature flag not found", "zh", "功能标志不存在"),
                        "feature-flag", 404),
                "Flag not found: " + flagKey,
                Map.of("flagKey", flagKey), "en");
    }

    public record CreateFlagRequest(
            @NotBlank String flagKey,
            String name,
            String description,
            @NotNull FeatureFlagType flagType,
            Object defaultValue,
            List<FeatureFlagVariant> variants,
            List<FeatureFlagTargetingRule> targetingRules,
            Boolean enabled,
            String owner,
            List<String> tags
    ) {}
}
