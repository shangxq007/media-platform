package com.example.platform.policy.featureflag.domain;

import java.time.Instant;

public record FeatureFlagTargetingRule(
        String ruleId,
        String flagKey,
        Integer priority,
        boolean enabled,
        String tenantId,
        String workspaceId,
        String userId,
        String role,
        String group,
        String tier,
        Double percentage,
        String region,
        String requestSource,
        String environment,
        Instant startAt,
        Instant endAt
) {
    public FeatureFlagTargetingRule forStorage(String key) {
        // Null priority has always sorted last in the evaluator.
        String id = ruleId == null ? "ffr_" + java.util.UUID.randomUUID().toString().replace("-", "") : ruleId;
        return new FeatureFlagTargetingRule(id, key, priority == null ? Integer.MAX_VALUE : priority,
                enabled, tenantId, workspaceId, userId, role, group, tier, percentage, region,
                requestSource, environment, startAt, endAt);
    }
}
