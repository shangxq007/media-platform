package com.example.platform.web.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NavigationDecisionServiceReasonCodeTest {

    private NavigationDecisionService service;
    private NavigationRegistryService registry;

    @BeforeEach
    void setUp() {
        registry = new NavigationRegistryService();
        service = new NavigationDecisionService(registry, mock(com.example.platform.policy.api.FeatureFlagEvaluator.class));
    }

    @Test
    void theCatalogHasOneDefinitionPerKeyAndNoAdminChildLeaksIntoMemberMenus() {
        var definitions = NavigationCanonicalRoutes.definitions();
        assertEquals(definitions.size(), registry.loadAllRouteDefinitions().size());
        assertEquals(definitions.size(), definitions.stream().map(FrontendRouteDefinition::routeKey).distinct().count());
        var profile = service.buildProfile("u", "t", "WEB", "FREE", Set.of("MEMBER"), Set.of("config:read"), Set.of());
        assertTrue(profile.routes().stream().anyMatch(d -> d.routeKey().equals("admin-routes")));
        assertFalse(profile.menuGroups().containsKey("admin"));
        assertTrue(profile.menuGroups().containsKey("main"));
        var admin = service.buildProfile("a", "t", "ADMIN", "FREE", Set.of("ADMIN"), Set.of(), Set.of());
        assertTrue(admin.menuGroups().get("admin").stream().anyMatch(d -> d.routeKey().equals("admin-dashboard")));
        assertTrue(admin.routes().stream().anyMatch(d -> d.routeKey().equals("admin-config")
                && !d.visible() && "NAV-403-PERM".equals(d.reasonCode())));
    }

    @Test
    void onlyAMatchingPolicyOffersAnUpgrade() {
        registry.saveRoute(new FrontendRouteDefinition("ai-features", "/ai", "Ai", "AI", null, "main",
                null, 20, null, List.of(), List.of(), List.of(), null, List.of(), List.of(),
                true, true, null, null, List.of()));
        for (var tier : List.of("FREE", "STANDARD")) {
            var route = service.evaluateRoutes("u", "t", "WEB", tier, Set.of(), Set.of(), Set.of()).stream()
                    .filter(d -> "ai-features".equals(d.routeKey())).findFirst().orElseThrow();
            assertEquals(tier.equals("STANDARD"), route.enabled());
            assertEquals(tier.equals("FREE") ? List.of("STANDARD", "PROFESSIONAL") : null, route.upgradeOptions());
        }
    }

    @Test
    void hiddenRouteWithRoleMismatchUsesNav403NotGeneric404() {
        registry.saveRoute(new FrontendRouteDefinition(
                "secret-admin", "/secret", "SecretPage", "Secret",
                null, "admin", null, 10,
                null, List.of(), List.of("ADMIN"), List.of(),
                null, List.of(), List.of(),
                true, true, null, null,
                List.of(), List.of(), null, null));

        var decision = service.evaluateRoutes(
                        "user-1", "tenant-1", "WEB", "ENTERPRISE",
                        Set.of("USER"), Set.of(), Set.of())
                .stream()
                .filter(d -> "secret-admin".equals(d.routeKey()))
                .findFirst()
                .orElseThrow();

        assertFalse(decision.visible());
        assertEquals("NAV-403-ROLE", decision.reasonCode());
    }

    @Test
    void meDashboardRegisteredInCanonicalRoutes() {
        assertTrue(registry.getRouteByKey("me-dashboard").isPresent());
        assertTrue(registry.getRouteByKey("me-billing").isEmpty());
        assertTrue(registry.getRouteByKey("me-credits").isEmpty());
        assertTrue(registry.getRouteByKey("me-usage").isPresent());
        assertTrue(registry.getRouteByKey("admin-billing-plans").isEmpty());
        assertTrue(registry.getRouteByKey("admin-quota-billing").isPresent());
    }
}
