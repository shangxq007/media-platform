package com.example.platform.analytics.nlq.api;

import com.example.platform.analytics.nlq.api.dto.*;
import com.example.platform.analytics.nlq.app.*;
import com.example.platform.analytics.nlq.domain.*;
import com.example.platform.policy.featureflag.FeatureFlagService;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.api.workspace.WorkspaceQueries;
import com.example.platform.shared.authorization.*;
import com.example.platform.analytics.nlq.NlqErrorCode;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/analytics/nlq")
public class NaturalLanguageQueryController {

    private final SqlGenerationService sqlGenerationService;
    private final SqlSafetyValidator sqlSafetyValidator;
    private final SqlScopeInjector sqlScopeInjector;
    private final SqlCostEstimator sqlCostEstimator;
    private final QueryExecutionService queryExecutionService;
    private final QueryCatalogService queryCatalogService;
    private final QueryHistoryService queryHistoryService;
    private final QueryAuditService queryAuditService;
    private final ChartSuggestionService chartSuggestionService;
    private final FeatureFlagService featureFlagService;
    private final CanonicalActorResolver actors;
    private final AuthorizationDecisionPort authorization;
    private final WorkspaceQueries workspaces;

    public NaturalLanguageQueryController(SqlGenerationService sqlGenerationService,
            SqlSafetyValidator sqlSafetyValidator, SqlScopeInjector sqlScopeInjector,
            SqlCostEstimator sqlCostEstimator, QueryExecutionService queryExecutionService,
            QueryCatalogService queryCatalogService, QueryHistoryService queryHistoryService,
            QueryAuditService queryAuditService, ChartSuggestionService chartSuggestionService,
            FeatureFlagService featureFlagService, CanonicalActorResolver actors,
            AuthorizationDecisionPort authorization, WorkspaceQueries workspaces) {
        this.actors = actors;
        this.authorization = authorization;
        this.workspaces = workspaces;
        this.sqlGenerationService = sqlGenerationService;
        this.sqlSafetyValidator = sqlSafetyValidator;
        this.sqlScopeInjector = sqlScopeInjector;
        this.sqlCostEstimator = sqlCostEstimator;
        this.queryExecutionService = queryExecutionService;
        this.queryCatalogService = queryCatalogService;
        this.queryHistoryService = queryHistoryService;
        this.queryAuditService = queryAuditService;
        this.chartSuggestionService = chartSuggestionService;
        this.featureFlagService = featureFlagService;
    }

    @PostMapping("/preview")
    public Map<String, Object> preview(@RequestBody NlqPreviewRequest request) {
        var actor = queryActor(request.userId(), request.workspaceId());
        var tenantId = actor.tenantId();
        var userId = actor.actorId();
        var allowedDatasetKeys = allowedKeys(actor, request.workspaceId(), request.roles(), request.permissions());
        var draft = draft(request.question(), actor, request.workspaceId(), allowedDatasetKeys);
        SqlSafetyResult safety = sqlSafetyValidator.validate(draft.sql(), new LinkedHashSet<>(allowedDatasetKeys));
        QueryCostEstimate costEstimate = sqlCostEstimator.estimate(draft.sql());
        String scopedSql = sqlScopeInjector.injectScope(draft.sql(), tenantId,
            request.workspaceId(), userId, false, false);

        String accessDecision = safety.safe() ? "ALLOWED" : "DENIED";
        queryAuditService.auditPreview(userId, tenantId, request.question(),
            draft.datasetKeys(), costEstimate.riskLevel(), accessDecision);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("previewId", draft.draftId());
        response.put("question", request.question());
        response.put("intent", draft.intent());
        response.put("datasets", draft.datasetKeys());
        response.put("sqlDraft", scopedSql);
        response.put("sqlExplanation", draft.explanation());
        response.put("parameters", draft.parameters());
        response.put("safety", Map.of(
            "safe", safety.safe(),
            "violations", safety.violations(),
            "riskLevel", costEstimate.riskLevel(),
            "requiresReview", costEstimate.requiresReview()
        ));
        response.put("accessDecision", accessDecision);
        response.put("riskLevel", costEstimate.riskLevel());
        response.put("requiresConfirmation", sqlCostEstimator.requiresConfirmation(costEstimate));
        response.put("chartSuggestions", draft.chartSuggestions());
        response.put("warnings", safety.violations());
        return response;
    }

    @PostMapping("/execute")
    public Map<String, Object> execute(@RequestBody NlqExecuteRequest request) {
        var actor = queryActor(request.userId(), request.workspaceId());
        var tenantId = actor.tenantId();
        var userId = actor.actorId();
        // Discovery alone does not authorize arbitrary SQL against a dataset.
        SqlSafetyResult safety = sqlSafetyValidator.validate(request.sql(), Set.of());
        if (!safety.safe()) {
            queryAuditService.auditAccessDenied(userId, tenantId, "", "SQL_UNSAFE");
            throw new PlatformException(NlqErrorCode.NLQ_SQL_UNSAFE);
        }

        QueryCostEstimate costEstimate = sqlCostEstimator.estimate(request.sql());
        if (costEstimate.requiresReview() && !Boolean.TRUE.equals(request.confirmed())) {
            throw new PlatformException(NlqErrorCode.NLQ_EXECUTION_REQUIRES_CONFIRMATION);
        }

        int maxRows = sqlCostEstimator.clampLimit(request.maxRows() != null ? request.maxRows() : 100);
        int timeout = sqlCostEstimator.getTimeoutSeconds(costEstimate);

        String scopedSql = sqlScopeInjector.injectScope(request.sql(), tenantId,
            request.workspaceId(), userId, false, false);
        Map<String, Object> scopeParams = sqlScopeInjector.buildScopeParameters(
            tenantId, request.workspaceId(), userId, false, false);

        QueryResult result = queryExecutionService.execute(scopedSql, scopeParams, maxRows, timeout);

        var history = queryHistoryService.record(result, userId, tenantId, request.workspaceId(),
                request.sql(), safety.referencedDatasets(), costEstimate.riskLevel());
        queryAuditService.auditExecute(userId, tenantId, result.queryId(), history.sqlHash(),
                history.datasets(), result.rowCount(), result.durationMs(), history.riskLevel(), history.status());
        if (!result.successful()) {
            throw new PlatformException(CommonErrorCode.INTERNAL_ERROR, "Query execution failed");
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("queryId", result.queryId());
        response.put("columns", result.columns());
        response.put("rows", result.rows());
        response.put("rowCount", result.rowCount());
        response.put("truncated", result.truncated());
        response.put("durationMs", result.durationMs());
        response.put("summary", result.summary());
        response.put("chartSuggestions", result.chartSuggestions());
        response.put("warnings", result.warnings());
        return response;
    }

    @PostMapping("/explain")
    public Map<String, Object> explain(@RequestBody NlqExplainRequest request) {
        var actor = queryActor(request.userId(), request.workspaceId());
        var userId = actor.actorId();
        var tenantId = actor.tenantId();
        var allowed = allowedKeys(actor, request.workspaceId(), request.roles(), request.permissions());
        var draft = draft(request.question(), actor, request.workspaceId(), allowed);
        queryAuditService.auditExplain(userId, tenantId, request.question(), draft.explanation());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("draftId", draft.draftId());
        response.put("intent", draft.intent());
        response.put("datasets", draft.datasetKeys());
        response.put("sql", draft.sql());
        response.put("explanation", draft.explanation());
        response.put("assumptions", draft.assumptions());
        response.put("confidence", draft.confidence());
        response.put("chartSuggestions", draft.chartSuggestions());
        return response;
    }

    @GetMapping("/datasets")
    public Map<String, Object> listDatasets(
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) String workspaceId,
            @RequestParam(required = false) List<String> roles,
            @RequestParam(required = false) List<String> permissions) {
        var actor = catalogActor(userId, workspaceId);
        // Historical query arguments are filters only. They cannot supply credentials.
        var datasets = visibleDatasets(actor, workspaceId, roles, permissions);
        queryAuditService.auditDatasetListed(actor.actorId(), actor.tenantId(), datasets.size());
        return Map.of("datasets", datasets, "total", datasets.size());
    }

    @GetMapping("/datasets/{datasetKey}")
    public Map<String, Object> getDataset(@PathVariable String datasetKey,
            @RequestParam(required = false) String workspaceId) {
        var actor = catalogActor(null, workspaceId);
        var dataset = visibleDatasets(actor, workspaceId, null, null).stream()
                .filter(item -> datasetKey.equals(item.datasetKey()))
                .findFirst().orElseThrow(() -> new PlatformException(
                        CommonErrorCode.RESOURCE_NOT_FOUND, "Dataset not found"));
        return Map.of("dataset", dataset);
    }

    private SqlDraft draft(String question, CanonicalActor actor, String workspaceId, List<String> allowed) {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("tenant_id", actor.tenantId());
        if (workspaceId != null) context.put("workspace_id", workspaceId);
        context.put("user_id", actor.actorId());
        var draft = sqlGenerationService.generateSql(question, context, allowed);
        if (!allowed.containsAll(draft.datasetKeys())) {
            throw new PlatformException(NlqErrorCode.NLQ_QUERY_ACCESS_DENIED);
        }
        return draft;
    }

    private List<String> allowedKeys(CanonicalActor actor, String workspaceId, List<String> roles, List<String> permissions) {
        var keys = visibleDatasets(actor, workspaceId, roles, permissions).stream().map(QueryDataset::datasetKey).toList();
        if (keys.isEmpty()) throw new PlatformException(NlqErrorCode.NLQ_QUERY_ACCESS_DENIED);
        return keys;
    }

    private CanonicalActor queryActor(String userId, String workspaceId) {
        var actor = catalogActor(userId, workspaceId);
        Map<String, String> attributes = new HashMap<>();
        attributes.put("tenantId", actor.tenantId());
        if (workspaceId != null) attributes.put("workspaceId", workspaceId);
        if (!featureFlagService.isEnabled("nlq.enabled", actor.actorId(), attributes, true)) {
            throw new PlatformException(NlqErrorCode.NLQ_DISABLED);
        }
        return actor;
    }

    private CanonicalActor catalogActor(String userId, String workspaceId) {
        var actor = actors.resolveCurrentActor().orElseThrow(() ->
                new PlatformException(CommonErrorCode.AUTHENTICATION_REQUIRED, "Authentication required"));
        if (userId != null && !userId.equals(actor.actorId())
                || actor.tenantId() == null || !actor.tenantId().equals(TenantContext.get())
                || workspaceId != null && (workspaceId.isBlank()
                    || !actor.tenantId().equals(workspaces.getWorkspace(workspaceId).tenantId()))) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Dataset scope unavailable");
        }
        return actor;
    }

    private List<QueryDataset> visibleDatasets(CanonicalActor actor, String workspaceId,
            List<String> roleFilter, List<String> permissionFilter) {
        var roles = actor.roles().stream().map(role -> role.toLowerCase(Locale.ROOT))
                .filter(role -> roleFilter == null || roleFilter.contains(role)).toList();
        var type = workspaceId == null ? AuthorizationResourceType.TENANT : AuthorizationResourceType.WORKSPACE;
        var resource = new AuthorizableResourceRef(type, workspaceId == null ? actor.tenantId() : workspaceId, actor.tenantId());
        var context = new AuthorizationContext("dataset-discovery", workspaceId, Map.of());
        var permissions = queryCatalogService.listDatasets().stream()
                .filter(QueryDataset::enabled)
                .filter(item -> item.allowedRoles().stream().anyMatch(roles::contains))
                .flatMap(item -> item.allowedPermissions().stream()).distinct()
                .filter(key -> permissionFilter == null || permissionFilter.contains(key))
                .filter(key -> {
                    var decision = authorization.decide(new AuthorizationRequest(actor,
                            new AuthorizationAction(key, type, "Read dataset catalog"), resource, context));
                    if ("RBAC_ERROR".equals(decision.reasonCode())) {
                        throw new PlatformException(CommonErrorCode.INTERNAL_ERROR, "Catalog authority unavailable");
                    }
                    return decision.allowed();
                }).toList();
        return queryCatalogService.listDatasets(actor.actorId(), actor.tenantId(), workspaceId,
                roles, permissions, List.of(), List.of());
    }

    @PostMapping("/chart-suggestions")
    public Map<String, Object> chartSuggestions(@RequestBody NlqChartSuggestionsRequest request) {
        var actor = queryActor(request.userId(), null);
        List<ChartSuggestion> suggestions = chartSuggestionService.suggest(
            request.columns() != null ? request.columns() : List.of(),
            request.rows() != null ? request.rows() : List.of());

        queryAuditService.auditChartSuggestions(actor.actorId(), actor.tenantId(), suggestions.size());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("suggestions", suggestions);
        return response;
    }
}
