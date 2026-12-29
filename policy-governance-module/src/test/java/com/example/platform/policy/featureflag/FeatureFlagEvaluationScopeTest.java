package com.example.platform.policy.featureflag;

import com.example.platform.policy.featureflag.domain.*;
import com.example.platform.policy.featureflag.AppFeaturesProperties;
import com.example.platform.policy.featureflag.FeatureFlagService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FeatureFlagEvaluationScopeTest {

    private FeatureFlagService service;
    private LocalFeatureFlagProvider localProvider;

    @BeforeEach
    void setUp() {
        localProvider = new LocalFeatureFlagProvider();
        AppFeaturesProperties props = new AppFeaturesProperties();
        OpenFeatureFlagEvaluator openFeatureEvaluator = new OpenFeatureFlagEvaluator();
        service = new FeatureFlagService(localProvider, openFeatureEvaluator, props);
    }

    @Test
    void scopeAggregationFlagCreated() {
        FeatureFlagDefinition def = new FeatureFlagDefinition(
                "scope.queryAggregation.enabled", "Scoped Aggregation",
                "Controls Scoped query aggregation feature",
                FeatureFlagType.BOOLEAN, true,
                List.of(), List.of(), true, "platform", List.of("scope", "query"),
                null, null, false
        );
        FeatureFlagDefinition created = service.createFlag(def);
        assertEquals("scope.queryAggregation.enabled", created.flagKey());
    }

    @Test
    void scopeAggregationFlagEvaluatesForAdmin() {
        service.createFlag(new FeatureFlagDefinition(
                "scope.aggregation.admin", "Scoped Admin", null,
                FeatureFlagType.BOOLEAN, true,
                List.of(), List.of(), true, "platform", List.of("scope"),
                null, null, false
        ));
        localProvider.saveRule("scope.aggregation.admin", new FeatureFlagTargetingRule(
                "r-test-admin", "scope.aggregation.admin", 10, true,
                null, null, null, "ADMIN", null, null,
                null, null, null, null, null, null
        ));

        FeatureFlagContext ctx = new FeatureFlagContext(
                "tenant-1", "ws-1", "user-1", List.of("ADMIN"), List.of(),
                null, "api", null, null, null, Map.of());
        FeatureFlagEvaluationResult result = service.evaluate(
                new FeatureFlagEvaluationRequest("scope.aggregation.admin", ctx, false));

        assertTrue(result.decision().enabled());
        assertEquals("RULE_MATCHED", result.decision().reasonCode());
    }

    @Test
    void scopeAggregationFlagDeniedForNonAdmin() {
        service.createFlag(new FeatureFlagDefinition(
                "scope.aggregation.role", "Scoped Role", null,
                FeatureFlagType.BOOLEAN, true,
                List.of(), List.of(), true, "platform", List.of("scope"),
                null, null, false
        ));
        localProvider.saveRule("scope.aggregation.role", new FeatureFlagTargetingRule(
                "r-test-role", "scope.aggregation.role", 10, true,
                null, null, null, "ADMIN", null, null,
                null, null, null, null, null, null
        ));

        FeatureFlagContext ctx = new FeatureFlagContext(
                "tenant-1", "ws-1", "user-1", List.of("USER"), List.of(),
                null, "api", null, null, null, Map.of());
        FeatureFlagEvaluationResult result = service.evaluate(
                new FeatureFlagEvaluationRequest("scope.aggregation.role", ctx, false));

        assertFalse(result.decision().enabled());
        assertEquals("NO_MATCHING_RULE", result.decision().reasonCode());
    }

    @Test
    void scopePlaygroundFlag() {
        service.createFlag(new FeatureFlagDefinition(
                "scope.playground.enabled", "Scoped Playground", null,
                FeatureFlagType.BOOLEAN, false,
                List.of(), List.of(), true, "platform", List.of("scope"),
                null, null, false
        ));

        FeatureFlagContext ctx = new FeatureFlagContext(
                "tenant-1", null, null, List.of(), List.of(),
                null, null, null, null, null, Map.of());
        FeatureFlagEvaluationResult result = service.evaluate(
                new FeatureFlagEvaluationRequest("scope.playground.enabled", ctx, false));

        assertFalse(result.decision().enabled());
    }

    @Test
    void scopeDepthLimitFlag() {
        FeatureFlagDefinition def = new FeatureFlagDefinition(
                "scope.depth.limit.enabled", "Scoped Depth Limit", null,
                FeatureFlagType.BOOLEAN, true,
                List.of(), List.of(), true, "platform", List.of("scope", "security"),
                null, null, false
        );
        service.createFlag(def);

        List<FeatureFlagDefinition> flags = service.listFlags();
        assertTrue(flags.stream()
                .anyMatch(f -> "scope.depth.limit.enabled".equals(f.flagKey())));
    }

    @Test
    void scopeComplexityCheckFlag() {
        service.createFlag(new FeatureFlagDefinition(
                "scope.complexity.check.enabled", "Scoped Complexity", null,
                FeatureFlagType.BOOLEAN, true,
                List.of(), List.of(), true, "platform", List.of("scope", "security"),
                null, null, false
        ));

        FeatureFlagEvaluationResult result = service.evaluate(
                new FeatureFlagEvaluationRequest("scope.complexity.check.enabled", null, true));

        assertNotNull(result);
        assertNotNull(result.decision());
    }

    @Test
    void scopeFlagWithTierRestriction() {
        service.createFlag(new FeatureFlagDefinition(
                "scope.tier.flag", "Scoped Tier", null,
                FeatureFlagType.BOOLEAN, true,
                List.of(), List.of(), true, "platform", List.of("scope"),
                null, null, false
        ));
        localProvider.saveRule("scope.tier.flag", new FeatureFlagTargetingRule(
                "r-test-tier", "scope.tier.flag", 10, true,
                null, null, null, null, null, "enterprise",
                null, null, null, null, null, null
        ));

        FeatureFlagContext enterpriseCtx = new FeatureFlagContext(
                "tenant-1", null, null, List.of(), List.of(),
                "enterprise", null, null, null, null, Map.of());
        FeatureFlagEvaluationResult enterpriseResult = service.evaluate(
                new FeatureFlagEvaluationRequest("scope.tier.flag", enterpriseCtx, false));
        assertTrue(enterpriseResult.decision().enabled());

        FeatureFlagContext freeCtx = new FeatureFlagContext(
                "tenant-1", null, null, List.of(), List.of(),
                "free", null, null, null, null, Map.of());
        FeatureFlagEvaluationResult freeResult = service.evaluate(
                new FeatureFlagEvaluationRequest("scope.tier.flag", freeCtx, false));
        assertFalse(freeResult.decision().enabled());
    }

    @Test
    void scopeFlagWithPercentageRollout() {
        service.createFlag(new FeatureFlagDefinition(
                "scope.rollout.flag", "Scoped Rollout", null,
                FeatureFlagType.BOOLEAN, true,
                List.of(), List.of(), true, "platform", List.of("scope"),
                null, null, false
        ));
        localProvider.saveRule("scope.rollout.flag", new FeatureFlagTargetingRule(
                "r-test-rollout", "scope.rollout.flag", 10, true,
                null, null, null, null, null, null,
                100.0, null, null, null, null, null
        ));

        FeatureFlagContext ctx = new FeatureFlagContext(
                null, null, "user-1", List.of(), List.of(),
                null, null, null, null, null, Map.of());
        FeatureFlagEvaluationResult result = service.evaluate(
                new FeatureFlagEvaluationRequest("scope.rollout.flag", ctx, false));

        assertTrue(result.decision().enabled());
    }

    @Test
    void scopeBatchEvaluation() {
        service.createFlag(new FeatureFlagDefinition(
                "scope.batch.1", "GQL Batch 1", null,
                FeatureFlagType.BOOLEAN, true,
                List.of(), List.of(), true, "platform", List.of(),
                null, null, false
        ));
        service.createFlag(new FeatureFlagDefinition(
                "scope.batch.2", "GQL Batch 2", null,
                FeatureFlagType.BOOLEAN, true,
                List.of(), List.of(), true, "platform", List.of(),
                null, null, false
        ));

        List<FeatureFlagEvaluationRequest> requests = List.of(
                new FeatureFlagEvaluationRequest("scope.batch.1", null, true),
                new FeatureFlagEvaluationRequest("scope.batch.2", null, false)
        );
        List<FeatureFlagEvaluationResult> results = service.evaluateBatch(requests);

        assertEquals(2, results.size());
    }

    @Test
    void scopeFlagWithTimeBasedRule() {
        service.createFlag(new FeatureFlagDefinition(
                "scope.time.flag", "Scoped Time", null,
                FeatureFlagType.BOOLEAN, true,
                List.of(), List.of(), true, "platform", List.of("scope"),
                null, null, false
        ));
        localProvider.saveRule("scope.time.flag", new FeatureFlagTargetingRule(
                "r-test-time", "scope.time.flag", 10, true,
                "tenant-1", null, null, null, null, null,
                null, null, null, null,
                Instant.now().minusSeconds(100),
                Instant.now().plusSeconds(100)
        ));

        FeatureFlagContext ctx = new FeatureFlagContext(
                "tenant-1", null, null, List.of(), List.of(),
                null, null, null, null, null, Map.of());
        FeatureFlagEvaluationResult result = service.evaluate(
                new FeatureFlagEvaluationRequest("scope.time.flag", ctx, false));

        assertTrue(result.decision().enabled());
    }
}
