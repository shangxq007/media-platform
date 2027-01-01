package com.example.platform.web.navigation;

import com.example.platform.identity.app.PermissionService;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
@Tag(name = "Navigation API", description = "Dynamic navigation and route visibility evaluation")
public class NavigationController {

    private final NavigationDecisionService decisions;
    private final PermissionService permissions;
    private final CanonicalActorResolver actors;

    public NavigationController(NavigationDecisionService decisions, PermissionService permissions,
                                CanonicalActorResolver actors) {
        this.decisions = decisions;
        this.permissions = permissions;
        this.actors = actors;
    }

    @GetMapping("/me/navigation")
    @Operation(summary = "Get the current member's navigation profile")
    public ResponseEntity<NavigationDecisionService.NavigationProfile> getNavigation() {
        var actor = currentMember();
        return ResponseEntity.ok(decisions.buildProfile(actor.actorId(), actor.tenantId(), "WEB", null,
                actor.roles(), currentPermissions(actor), Set.of()));
    }

    @GetMapping("/me/routes")
    @Operation(summary = "Get route visibility decisions for the current member")
    public ResponseEntity<List<NavigationDecisionService.RouteVisibilityDecision>> getRoutes() {
        var actor = currentMember();
        return ResponseEntity.ok(decisions.evaluateRoutes(actor.actorId(), actor.tenantId(), "WEB", null,
                actor.roles(), currentPermissions(actor), Set.of()));
    }

    @PostMapping("/navigation/preview")
    @Operation(summary = "Preview navigation with the administrator's current defaults")
    public ResponseEntity<NavigationDecisionService.NavigationProfile> previewNavigation(
            @RequestBody PreviewRequest request) {
        return preview(request, true);
    }

    @PostMapping("/admin/navigation/preview")
    @Operation(summary = "Preview navigation with empty simulation roles and permissions by default")
    public ResponseEntity<NavigationDecisionService.NavigationProfile> previewAdminNavigation(
            @RequestBody PreviewRequest request) {
        return preview(request, false);
    }

    private ResponseEntity<NavigationDecisionService.NavigationProfile> preview(PreviewRequest request,
                                                                              boolean useCallerDefaults) {
        var actor = currentMember();
        if (!actor.roles().contains("ADMIN")
                || request.tenantId() != null && !actor.tenantId().equals(request.tenantId())) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Tenant administrator required");
        }
        // Simulation inputs affect the presentation only. Authority stays with the current member.
        Set<String> roles = request.roles() != null ? Set.copyOf(request.roles())
                : useCallerDefaults ? actor.roles() : Set.of();
        Set<String> granted = request.permissions() != null ? Set.copyOf(request.permissions())
                : useCallerDefaults ? currentPermissions(actor) : Set.of();
        String source = request.source() != null ? request.source() : useCallerDefaults ? "WEB" : "ADMIN";
        return ResponseEntity.ok(decisions.buildProfile(
                request.userId() != null ? request.userId() : actor.actorId(), actor.tenantId(), source,
                request.tier(), roles, granted, request.features() != null ? Set.copyOf(request.features()) : Set.of()));
    }

    private CanonicalActor currentMember() {
        var actor = actors.resolveCurrentActor().orElseThrow(() ->
                new PlatformException(CommonErrorCode.AUTHENTICATION_REQUIRED, "Authentication required"));
        if (actor.actorType() != ActorType.USER || actor.accountId() == null || actor.accountId().isBlank()
                || actor.tenantId() == null || actor.tenantId().isBlank() || !actor.tenantId().equals(TenantContext.get())) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Tenant membership required");
        }
        return actor;
    }

    private Set<String> currentPermissions(CanonicalActor actor) {
        return permissions.resolveTenantPermissions(actor.actorId(), actor.tenantId());
    }

    public record PreviewRequest(
            String userId,
            String tenantId,
            String source,
            String tier,
            List<String> roles,
            List<String> permissions,
            List<String> features,
            List<String> entitlements
    ) {}
}
