package com.example.platform.web;

import com.example.platform.audit.app.AuditCategory;
import com.example.platform.entitlement.app.EntitlementPolicyService;
import com.example.platform.entitlement.app.EntitlementService;
import com.example.platform.identity.app.PermissionService;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.identity.api.workspace.WorkspaceQueries;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import com.example.platform.identity.api.dto.ProjectResponse;
import com.example.platform.policy.featureflag.FeatureFlagService;
import com.example.platform.policy.featureflag.domain.FeatureFlagDefinition;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.web.collaboration.SharedResourceService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/me")
public class MeController {

    private static final Logger log = LoggerFactory.getLogger(MeController.class);

    private final WorkspaceQueries workspaces;
    private final ProjectReadQuery projectQuery;
    private final PermissionService permissionService;
    private final EntitlementService entitlementService;
    private final EntitlementPolicyService entitlementPolicyService;
    private final FeatureFlagService featureFlagService;
    private final AuditPort auditPort;
    private final SharedResourceService sharedResourceService;

    public MeController(WorkspaceQueries workspaces,
                        ProjectReadQuery projectQuery,
                        PermissionService permissionService,
                        EntitlementService entitlementService,
                        EntitlementPolicyService entitlementPolicyService,
                        FeatureFlagService featureFlagService,
                        AuditPort auditPort,
                        SharedResourceService sharedResourceService) {
        this.workspaces = workspaces;
        this.projectQuery = projectQuery;
        this.permissionService = permissionService;
        this.entitlementService = entitlementService;
        this.entitlementPolicyService = entitlementPolicyService;
        this.featureFlagService = featureFlagService;
        this.auditPort = auditPort;
        this.sharedResourceService = sharedResourceService;
    }

    @GetMapping("/dashboard")
    @Operation(description = "Personal recent projects across authorized workspaces, or a verified workspace selection.",
            parameters = @Parameter(name = "workspaceId", in = ParameterIn.QUERY,
                    description = "One active workspace membership. Omit for the personal aggregate.",
                    schema = @Schema(type = "string", minLength = 1)))
    public ResponseEntity<Map<String, Object>> getDashboard(HttpServletRequest req) {
        CallerContext ctx = buildCallerContext(req);
        String tenantId = ctx.tenantId();
        String userId = ctx.userId();

        if (tenantId == null || !tenantId.equals(TenantContext.get()) || userId == null || "anonymous".equals(userId)) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Dashboard unavailable");
        }
        String[] selection = req.getParameterValues("workspaceId");
        if (selection != null && (selection.length != 1 || selection[0].isBlank())) {
            throw new PlatformException(CommonErrorCode.INVALID_REQUEST, "One workspace is required");
        }
        String workspaceId = selection == null ? null : selection[0];
        Map<String, Object> dashboard = new LinkedHashMap<>();
        dashboard.put("scope", workspaceId == null ? "PERSONAL" : "WORKSPACE");
        dashboard.put("tenantId", tenantId);
        dashboard.put("userId", userId != null ? maskUserId(userId) : "anonymous");
        dashboard.put("timestamp", Instant.now().toString());

        dashboard.put("workspace", workspaceId == null
                ? Map.of("role", resolveUserRole(userId, tenantId))
                : selectedWorkspace(tenantId, userId, workspaceId));

        Map<String, Object> capabilities = new LinkedHashMap<>();
        try {
            if (tenantId == null || tenantId.isBlank()) {
                throw new IllegalArgumentException("Tenant context is required");
            }
            String tier = entitlementPolicyService.getTier(tenantId);
            capabilities.put("commercialTierMetadata", tier);
            capabilities.put("authority", "EffectiveCapabilityView");
        } catch (Exception e) {
            log.warn("Failed to resolve capabilities: {}", e.getMessage());
            capabilities.put("tier", "UNKNOWN");
        }
        dashboard.put("capabilities", capabilities);

        List<Map<String, Object>> featureFlags = new ArrayList<>();
        try {
            for (FeatureFlagDefinition flag : featureFlagService.listFlags()) {
                Map<String, Object> ff = new LinkedHashMap<>();
                ff.put("flagKey", flag.flagKey());
                ff.put("displayName", flag.name());
                ff.put("enabled", flag.enabled());
                ff.put("description", flag.description());
                featureFlags.add(ff);
            }
        } catch (Exception e) {
            log.warn("Failed to list feature flags: {}", e.getMessage());
        }
        dashboard.put("featureFlags", featureFlags);

        var recentProjects = visibleProjects(tenantId, workspaceId).stream().limit(5)
                .map(project -> {
                    var summary = projectToMap(project);
                    if (workspaceId != null) summary.put("workspaceId", project.workspaceId());
                    return summary;
                }).toList();
        dashboard.put("recentProjects", recentProjects);
        dashboard.put("quickActions", buildQuickActions(userId, tenantId));

        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("period", java.time.YearMonth.now().toString());
        usage.put("authority", "entitlement.quota");
        dashboard.put("usage", usage);

        Map<String, Object> onboarding = new LinkedHashMap<>();
        onboarding.put("hasProjects", !recentProjects.isEmpty());
        onboarding.put("hasCompletedProfile", userId != null && !userId.equals("anonymous"));
        onboarding.put("hasInvitedTeamMembers", false);
        onboarding.put("hasCompletedFirstExport", false);
        onboarding.put("hasSetBilling", false);
        dashboard.put("onboarding", onboarding);

        auditPort.record("USER", "VIEW_DASHBOARD", AuditCategory.IDENTITY.name(),
                "DASHBOARD", "summary", null);
        return ResponseEntity.ok(dashboard);
    }

    @GetMapping("/projects")
    public ResponseEntity<Map<String, Object>> getProjects(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || "anonymousUser".equals(authentication.getPrincipal())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "status", 401,
                    "title", "Authentication Required",
                    "detail", "An authenticated identity is required"));
        }
        String tenantId = TenantContext.get();
        if (tenantId == null || tenantId.isBlank()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "status", 403,
                    "title", "Forbidden",
                    "detail", "Authenticated tenant scope is required"));
        }
        if (page < 0 || size <= 0) throw new IllegalArgumentException("Invalid project page or size");
        var projects = visibleProjects(tenantId, null);
        int total = projects.size();
        int from = (int) Math.min((long) page * size, total);
        int to = from + Math.min(size, total - from);
        return ResponseEntity.ok(Map.of(
                "projects", projects.subList(from, to).stream().map(this::projectToMap).toList(),
                "total", total, "page", page, "size", size));
    }

    private Map<String, Object> selectedWorkspace(String tenantId, String userId, String id) {
        var workspace = workspaces.listWorkspacesForUser(userId).stream()
                .filter(w -> id.equals(w.id()) && tenantId.equals(w.tenantId()) && "ACTIVE".equals(w.status()))
                .findFirst().orElseThrow(MeController::unavailable);
        // The owner rechecks access for the selected workspace. Only project our own membership.
        var member = workspaces.listMembers(id).stream()
                .filter(m -> id.equals(m.workspaceId()) && userId.equals(m.userId()) && "ACTIVE".equals(m.status()))
                .findFirst().orElseThrow(MeController::unavailable);
        return Map.of("id", workspace.id(), "name", workspace.name(),
                "status", workspace.status(), "role", member.role());
    }

    private static PlatformException unavailable() {
        return new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Workspace unavailable");
    }

    private List<ProjectResponse> visibleProjects(String tenantId, String workspaceId) {
        return projectQuery.listProjects(tenantId).stream()
                .filter(project -> workspaceId == null || workspaceId.equals(project.workspaceId()))
                .sorted(Comparator.comparing(ProjectResponse::createdAt,
                        Comparator.nullsLast(Comparator.reverseOrder())).thenComparing(ProjectResponse::id))
                .toList();
    }

    @GetMapping("/shared-resources")
    public ResponseEntity<Map<String, Object>> getSharedResources(HttpServletRequest req) {
        CallerContext ctx = buildCallerContext(req);
        String tenantId = ctx.tenantId() != null ? ctx.tenantId() : TenantContext.get();
        String userId = ctx.userId();
        if (tenantId == null || tenantId.isBlank() || !tenantId.equals(TenantContext.get())
                || userId == null || userId.isBlank() || "anonymous".equals(userId)) {
            throw new SecurityException("Authenticated recipient required");
        }
        return ResponseEntity.ok(sharedResourceService.listSharedResources(tenantId, userId));
    }

    @GetMapping("/exports")
    public ResponseEntity<Map<String, Object>> getExports(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exports", Collections.emptyList());
        result.put("total", 0);
        result.put("page", page);
        result.put("size", size);
        result.put("note", "EXPORTS_MODULE_STUB");
        return ResponseEntity.ok(result);
    }

    @GetMapping("/reports")
    public ResponseEntity<Map<String, Object>> getReports(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reports", Collections.emptyList());
        result.put("total", 0);
        result.put("page", page);
        result.put("size", size);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/notifications")
    public ResponseEntity<Map<String, Object>> getNotifications(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("notifications", Collections.emptyList());
        result.put("total", 0);
        result.put("page", page);
        result.put("size", size);
        result.put("unreadCount", 0);
        return ResponseEntity.ok(result);
    }

    @PostMapping("/notifications/{id}/read")
    public ResponseEntity<Map<String, Object>> markNotificationRead(@PathVariable String id) {
        return ResponseEntity.ok(Map.of("id", id, "status", "READ"));
    }

    @GetMapping("/feedback")
    public ResponseEntity<Map<String, Object>> getFeedback(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("feedback", Collections.emptyList());
        result.put("total", 0);
        result.put("page", page);
        result.put("size", size);
        return ResponseEntity.ok(result);
    }

    @PostMapping("/feedback")
    public ResponseEntity<Map<String, Object>> submitFeedback(
            @RequestBody Map<String, Object> body, HttpServletRequest req) {
        CallerContext ctx = buildCallerContext(req);
        String userId = ctx.userId();
        String type = (String) body.getOrDefault("type", "GENERAL");
        String severity = (String) body.getOrDefault("severity", "low");
        String title = (String) body.get("title");
        String description = (String) body.get("description");

        if (title == null || title.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "errorCode", "VALIDATION_ERROR",
                    "message", "Title is required",
                    "details", Map.of("field", "title")
            ));
        }

        String id = ("fb_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        auditPort.record("USER", "SUBMIT_FEEDBACK", AuditCategory.IDENTITY.name(), "FEEDBACK", id,
                Map.of("type", type, "severity", severity));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("type", type);
        result.put("severity", severity);
        result.put("status", "OPEN");
        result.put("title", title);
        result.put("createdAt", Instant.now().toString());
        return ResponseEntity.ok(result);
    }

    private CallerContext buildCallerContext(HttpServletRequest req) {
        String path = req.getRequestURI();
        String source = path.startsWith("/api/mcp/") ? CallerContext.SOURCE_MCP : CallerContext.SOURCE_WEB;
        String authType = source.equals(CallerContext.SOURCE_MCP) ? CallerContext.AUTH_API_KEY : CallerContext.AUTH_JWT;
        Object subject = req.getAttribute("jwt.subject");
        String userId = subject != null ? subject.toString() : "anonymous";
        Object tenantAttr = req.getAttribute("jwt.tenantId");
        String tenantId = tenantAttr != null ? tenantAttr.toString() : TenantContext.get();
        return new CallerContext(source, userId, tenantId, authType, null);
    }

    private String resolveUserRole(String userId, String tenantId) {
        if (userId == null || tenantId == null || "anonymous".equals(userId)) return "VIEWER";
        try {
            Set<String> permissions = permissionService.resolveTenantPermissions(userId, tenantId);
            if (permissions.contains("ADMIN")) return "ADMIN";
            if (permissions.contains("WRITE")) return "MEMBER";
            return "VIEWER";
        } catch (Exception e) {
            return "VIEWER";
        }
    }

    private List<Map<String, Object>> buildQuickActions(String userId, String tenantId) {
        List<Map<String, Object>> actions = new ArrayList<>();
        boolean canAdmin = false;
        try {
            if (userId != null && tenantId != null && !"anonymous".equals(userId)) {
                Set<String> perms = permissionService.resolveTenantPermissions(userId, tenantId);
                canAdmin = perms.contains("ADMIN") || perms.contains("MEMBER_MANAGE");
            }
        } catch (Exception e) {
            log.debug("Failed to check admin permission: {}", e.getMessage());
        }
        actions.add(Map.of("key", "new_project", "label", "New Project", "icon", "➕", "path", "/project/new", "enabled", true, "visible", true));
        actions.add(Map.of("key", "upload_media", "label", "Upload Media", "icon", "📁", "path", "/", "enabled", true, "visible", true));
        actions.add(Map.of("key", "try_demo", "label", "Try Demo", "icon", "🎬", "path", "/?demo=true", "enabled", true, "visible", true));
        actions.add(adminAction("invite_team", "Invite Team", "👥", "/workspace/current/members", canAdmin));
        actions.add(Map.of("key", "view_reports", "label", "View Reports", "icon", "📊", "path", "/me/reports", "enabled", true, "visible", true));
        actions.add(adminAction("manage_billing", "Manage Billing", "💳", "/me/billing", canAdmin));
        return actions;
    }

    private static Map<String, Object> adminAction(String key, String label, String icon, String path, boolean enabled) {
        var action = new LinkedHashMap<String, Object>();
        action.put("key", key);
        action.put("label", label);
        action.put("icon", icon);
        action.put("path", path);
        action.put("visible", true);
        action.put("enabled", enabled);
        if (!enabled) action.put("disabledReason", "ADMIN_PERMISSION_REQUIRED");
        return Map.copyOf(action);
    }

    private Map<String, Object> projectToMap(ProjectResponse p) {
        Map<String, Object> proj = new LinkedHashMap<>();
        proj.put("id", p.id());
        proj.put("name", p.name());
        proj.put("description", p.description() != null ? p.description() : "");
        proj.put("tenantId", p.tenantId());
        proj.put("status", p.status());
        proj.put("createdAt", p.createdAt() != null ? p.createdAt().toString() : null);
        return proj;
    }

    private String maskUserId(String userId) {
        if (userId == null || userId.length() <= 4) return "***";
        return userId.substring(0, 2) + "***" + userId.substring(userId.length() - 2);
    }
}
