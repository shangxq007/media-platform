package com.example.platform.policy.featureflag;

import com.example.platform.policy.featureflag.domain.FeatureFlagDefinition;
import com.example.platform.policy.featureflag.domain.FeatureFlagTargetingRule;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory persistence for unit tests without a database. */
public class InMemoryFeatureFlagPersistence implements FeatureFlagPersistence {

    private final ConcurrentHashMap<String, FeatureFlagDefinition> flags = new ConcurrentHashMap<>();

    @Override
    public Optional<FeatureFlagDefinition> findByKey(String flagKey) {
        return Optional.ofNullable(flags.get(flagKey));
    }

    @Override
    public List<FeatureFlagDefinition> findAll() {
        return List.copyOf(flags.values());
    }

    @Override
    public FeatureFlagDefinition save(FeatureFlagDefinition definition) {
        String key = definition.flagKey();
        List<FeatureFlagTargetingRule> rules = definition.targetingRules() == null
                ? List.of() : definition.targetingRules().stream().map(rule -> rule.forStorage(key)).toList();
        FeatureFlagDefinition stored = copy(definition, rules);
        flags.put(key, stored);
        return stored;
    }

    private FeatureFlagDefinition update(String key, java.util.function.UnaryOperator<FeatureFlagDefinition> edit) {
        return flags.compute(key, (k, existing) -> {
            if (existing == null) throw new IllegalArgumentException("Flag not found: " + k);
            return edit.apply(existing);
        });
    }

    @Override
    public FeatureFlagDefinition changeState(String flagKey, boolean enabled, boolean archive) {
        return update(flagKey, def -> new FeatureFlagDefinition(
                flagKey, def.name(), def.description(), def.flagType(), def.defaultValue(), def.variants(),
                def.targetingRules(), enabled, def.owner(), def.tags(), def.createdAt(), java.time.Instant.now(),
                archive || def.archived()));
    }

    @Override
    public boolean delete(String flagKey) {
        return flags.remove(flagKey) != null;
    }

    @Override
    public FeatureFlagTargetingRule saveRule(String flagKey, FeatureFlagTargetingRule rule) {
        var stored = rule.forStorage(flagKey);
        update(flagKey, def -> {
            var rules = new ArrayList<>(def.targetingRules());
            rules.add(stored);
            return copy(def, List.copyOf(rules));
        });
        return stored;
    }

    @Override
    public List<FeatureFlagTargetingRule> findRules(String flagKey) {
        return findByKey(flagKey).map(FeatureFlagDefinition::targetingRules).orElse(List.of());
    }

    @Override
    public void clearRules(String flagKey) {
        update(flagKey, def -> copy(def, List.of()));
    }

    private static FeatureFlagDefinition copy(FeatureFlagDefinition def, List<FeatureFlagTargetingRule> ruleList) {
        return new FeatureFlagDefinition(
                def.flagKey(), def.name(), def.description(), def.flagType(), def.defaultValue(),
                def.variants(), ruleList, def.enabled(), def.owner(), def.tags(),
                def.createdAt(), def.updatedAt(), def.archived());
    }
}
