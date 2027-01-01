package com.example.platform.policy.featureflag;

import com.example.platform.policy.api.FeatureFlagEvaluator;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import com.example.platform.policy.featureflag.domain.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
@DependsOn("openFeatureLifecycle")
public class FeatureFlagService implements FeatureFlagEvaluator {

    private static final Logger log = LoggerFactory.getLogger(FeatureFlagService.class);

    private final LocalFeatureFlagProvider localProvider;

    public FeatureFlagService(LocalFeatureFlagProvider localProvider) {
        this.localProvider = localProvider;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void verifyControlPlane() {
        // Keep the startup read/decode check without a second mutable authority.
        log.info("Feature flags loaded: {} definitions", listFlags().size());
    }

    @Override
    public boolean isEnabled(
            String flagKey, String targetingKey, Map<String, String> attributes, boolean defaultValue) {
        FeatureFlagContext context = new FeatureFlagContext(
                attributes == null ? null : attributes.get("tenantId"),
                attributes == null ? null : attributes.get("workspaceId"),
                targetingKey,
                List.of(), List.of(), null, "server", null, null, null,
                attributes == null ? Map.of() : new HashMap<>(attributes));
        return evaluate(new FeatureFlagEvaluationRequest(flagKey, context, defaultValue)).decision().enabled();
    }

    public FeatureFlagEvaluationResult evaluate(FeatureFlagEvaluationRequest request) {
        FeatureFlagDecision decision = localProvider.evaluate(request);
        return new FeatureFlagEvaluationResult(decision);
    }

    public List<FeatureFlagEvaluationResult> evaluateBatch(List<FeatureFlagEvaluationRequest> requests) {
        List<FeatureFlagDecision> decisions = localProvider.evaluateBatch(requests);
        return decisions.stream()
                .map(FeatureFlagEvaluationResult::new)
                .collect(Collectors.toList());
    }

    public FeatureFlagDefinition createFlag(FeatureFlagDefinition definition) {
        FeatureFlagDefinition toSave = definition;
        if (definition.createdAt() == null) {
            toSave = new FeatureFlagDefinition(
                    definition.flagKey(), definition.name(), definition.description(),
                    definition.flagType(), definition.defaultValue(), definition.variants(),
                    definition.targetingRules(), definition.enabled(), definition.owner(),
                    definition.tags(), Instant.now(), Instant.now(), false
            );
        }
        return localProvider.saveFlag(toSave);
    }

    public Optional<FeatureFlagDefinition> getFlag(String flagKey) {
        return localProvider.getFlag(flagKey);
    }

    public List<FeatureFlagDefinition> listFlags() {
        return localProvider.listFlags();
    }

    public FeatureFlagDefinition updateFlag(String flagKey, FeatureFlagDefinition definition) {
        var existing = getFlag(flagKey).orElseThrow(() -> new IllegalArgumentException("Flag not found: " + flagKey));
        FeatureFlagDefinition updated = new FeatureFlagDefinition(
                flagKey, definition.name(), definition.description(),
                definition.flagType(), definition.defaultValue(), definition.variants(),
                definition.targetingRules(), definition.enabled(), definition.owner(),
                definition.tags(), existing.createdAt(), Instant.now(), existing.archived()
        );
        return localProvider.saveFlag(updated);
    }

    public FeatureFlagDefinition enableFlag(String flagKey) {
        return localProvider.changeState(flagKey, true, false);
    }

    public FeatureFlagDefinition disableFlag(String flagKey) {
        return localProvider.changeState(flagKey, false, false);
    }

    public FeatureFlagDefinition archiveFlag(String flagKey) {
        return localProvider.changeState(flagKey, false, true);
    }

    public FeatureFlagTargetingRule addTargetingRule(String flagKey, FeatureFlagTargetingRule rule) {
        return localProvider.saveRule(flagKey, rule);
    }

    public List<FeatureFlagTargetingRule> getTargetingRules(String flagKey) {
        return localProvider.getRules(flagKey);
    }

    public List<FeatureFlagDefinition> getFlagsForContext(FeatureFlagContext context) {
        return listFlags().stream()
                .filter(f -> !f.archived())
                .collect(Collectors.toList());
    }
}
