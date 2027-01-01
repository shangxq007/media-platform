package com.example.platform.web.navigation;

import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class NavigationRegistryService {

    private final Map<String, FrontendRouteDefinition> routeDefinitions = new ConcurrentHashMap<>();
    private final List<NavigationPolicy> policies = List.of(new NavigationPolicy(
            "pol-free-ai", "ai-features", "ENTITLEMENT", "tier=FREE", "DISABLE",
            "NAV-403-TIER", "AI features require a paid tier",
            List.of("STANDARD", "PROFESSIONAL"), 10, true));

    public NavigationRegistryService() {
        NavigationCanonicalRoutes.definitions().forEach(this::saveRoute);
    }

    public List<FrontendRouteDefinition> loadAllRouteDefinitions() {
        return routeDefinitions.values().stream().sorted(Comparator.comparing(FrontendRouteDefinition::routeKey)).toList();
    }

    public Optional<FrontendRouteDefinition> getRouteByKey(String routeKey) {
        return Optional.ofNullable(routeDefinitions.get(routeKey));
    }

    void saveRoute(FrontendRouteDefinition def) {
        if (routeDefinitions.putIfAbsent(def.routeKey(), def) != null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "Route already exists");
        }
    }

    FrontendRouteDefinition updateRoute(String key, java.util.function.UnaryOperator<FrontendRouteDefinition> edit) {
        var result = routeDefinitions.computeIfPresent(key, (ignored, existing) -> edit.apply(existing));
        if (result == null) throw new IllegalArgumentException("Route not found: " + key);
        return result;
    }

    List<NavigationPolicy> loadAllPolicies() {
        return policies;
    }
}
