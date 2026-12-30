package com.example.platform.ai.domain;

import java.util.List;

/**
 * Ordered candidates. Only unavailable targets may be skipped before dispatch.
 */
public record RoutePlan(List<RouteTarget> targets) {

    public RoutePlan {
        if (targets == null || targets.isEmpty()) {
            throw new IllegalArgumentException("targets must not be empty");
        }
        targets = List.copyOf(targets);
    }

    public RouteTarget primary() {
        return targets.getFirst();
    }
}
