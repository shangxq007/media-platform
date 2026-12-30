package com.example.platform.web.navigation;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/admin/navigation")
@Tag(name = "Route Management API", description = "Admin API for managing frontend route definitions and navigation policies")
public class RouteManagementController {

    private final NavigationRegistryService registryService;

    public RouteManagementController(NavigationRegistryService registryService) {
        this.registryService = registryService;
    }

    // Every management action targets the same process-wide catalog. The
    // tenant-scoped preview is served by NavigationController.
    @ModelAttribute
    void requirePlatformAdministrator(HttpServletRequest request) {
        if (!Boolean.TRUE.equals(request.getAttribute("identity.platformAdministrator"))) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    @GetMapping("/routes")
    @Operation(summary = "List all route definitions")
    public ResponseEntity<List<FrontendRouteDefinition>> listRoutes() {
        return ResponseEntity.ok(registryService.loadAllRouteDefinitions());
    }

    @PostMapping("/routes")
    @Operation(summary = "Create a new route definition")
    public ResponseEntity<FrontendRouteDefinition> createRoute(@RequestBody RouteDefinitionRequest request) {
        FrontendRouteDefinition def = new FrontendRouteDefinition(
                request.routeKey(), request.path(), request.componentKey(),
                request.title(), request.description(), request.menuGroup(),
                request.icon(), request.order(), request.parentRouteKey(),
                request.requiredPermissions(), request.requiredRoles(),
                request.requiredEntitlements(), request.requiredTier(),
                request.requiredFeatures(), request.supportedSources(),
                request.visible() != null ? request.visible() : true,
                request.enabled() != null ? request.enabled() : true,
                null, null, null
        );
        registryService.saveRoute(def);
        return ResponseEntity.status(HttpStatus.CREATED).body(def);
    }

    @PutMapping("/routes/{routeKey}")
    @Operation(summary = "Update an existing route definition")
    public ResponseEntity<FrontendRouteDefinition> updateRoute(
            @PathVariable String routeKey,
            @RequestBody RouteDefinitionRequest request) {
        return ResponseEntity.ok(registryService.updateRoute(routeKey, existing -> new FrontendRouteDefinition(
                routeKey,
                request.path() != null ? request.path() : existing.path(),
                request.componentKey() != null ? request.componentKey() : existing.componentKey(),
                request.title() != null ? request.title() : existing.title(),
                request.description() != null ? request.description() : existing.description(),
                request.menuGroup() != null ? request.menuGroup() : existing.menuGroup(),
                request.icon() != null ? request.icon() : existing.icon(),
                request.order() != null ? request.order() : existing.order(),
                request.parentRouteKey() != null ? request.parentRouteKey() : existing.parentRouteKey(),
                request.requiredPermissions() != null ? request.requiredPermissions() : existing.requiredPermissions(),
                request.requiredRoles() != null ? request.requiredRoles() : existing.requiredRoles(),
                request.requiredEntitlements() != null ? request.requiredEntitlements() : existing.requiredEntitlements(),
                request.requiredTier() != null ? request.requiredTier() : existing.requiredTier(),
                request.requiredFeatures() != null ? request.requiredFeatures() : existing.requiredFeatures(),
                request.supportedSources() != null ? request.supportedSources() : existing.supportedSources(),
                request.visible() != null ? request.visible() : existing.visible(),
                request.enabled() != null ? request.enabled() : existing.enabled(),
                existing.hiddenReason(),
                existing.disabledReason(),
                existing.upgradeOptions(), existing.requiredFeatureFlags(),
                existing.betaFlagKey(), existing.rolloutFlagKey())));
    }

    @PostMapping("/routes/{routeKey}/disable")
    @Operation(summary = "Disable a route")
    public ResponseEntity<Map<String, Object>> disableRoute(@PathVariable String routeKey) {
        return setEnabled(routeKey, false);
    }

    @PostMapping("/routes/{routeKey}/enable")
    @Operation(summary = "Enable a route")
    public ResponseEntity<Map<String, Object>> enableRoute(@PathVariable String routeKey) {
        return setEnabled(routeKey, true);
    }

    private ResponseEntity<Map<String, Object>> setEnabled(String routeKey, boolean enabled) {
        registryService.updateRoute(routeKey, existing -> new FrontendRouteDefinition(
                existing.routeKey(), existing.path(), existing.componentKey(),
                existing.title(), existing.description(), existing.menuGroup(),
                existing.icon(), existing.order(), existing.parentRouteKey(),
                existing.requiredPermissions(), existing.requiredRoles(),
                existing.requiredEntitlements(), existing.requiredTier(),
                existing.requiredFeatures(), existing.supportedSources(),
                existing.visible(), enabled, existing.hiddenReason(),
                enabled ? null : "Disabled by administrator", existing.upgradeOptions(),
                existing.requiredFeatureFlags(), existing.betaFlagKey(), existing.rolloutFlagKey()));
        return ResponseEntity.ok(Map.of("routeKey", routeKey, "enabled", enabled));
    }

    @GetMapping("/policies")
    @Operation(summary = "List all navigation policies")
    public ResponseEntity<List<NavigationPolicy>> listPolicies() {
        return ResponseEntity.ok(registryService.loadAllPolicies());
    }

    public record RouteDefinitionRequest(
            String routeKey,
            String path,
            String componentKey,
            String title,
            String description,
            String menuGroup,
            String icon,
            Integer order,
            String parentRouteKey,
            List<String> requiredPermissions,
            List<String> requiredRoles,
            List<String> requiredEntitlements,
            String requiredTier,
            List<String> requiredFeatures,
            List<String> supportedSources,
            Boolean visible,
            Boolean enabled
    ) {}
}
