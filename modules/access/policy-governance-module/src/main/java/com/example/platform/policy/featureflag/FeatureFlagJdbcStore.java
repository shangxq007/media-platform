package com.example.platform.policy.featureflag;

import com.example.platform.policy.featureflag.domain.FeatureFlagDefinition;
import com.example.platform.policy.featureflag.domain.FeatureFlagTargetingRule;
import com.example.platform.policy.featureflag.domain.FeatureFlagType;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Optional;

@Repository
public class FeatureFlagJdbcStore implements FeatureFlagPersistence {

    private final JdbcTemplate jdbc;

    public FeatureFlagJdbcStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // The definition and ordered rules must come from the same statement snapshot.
    private static final String DEFINITIONS = """
            SELECT f.*, (SELECT json_agg(r.rule_json::json ORDER BY r.priority, r.created_at, r.id)
                         FROM policy.feature_flag_targeting_rule r WHERE r.flag_key = f.flag_key) AS rules_json
            FROM policy.feature_flag_definition f
            """;

    public Optional<FeatureFlagDefinition> findByKey(String flagKey) {
        return jdbc.query(DEFINITIONS + " WHERE f.flag_key = ?", this::mapDefinition, flagKey).stream().findFirst();
    }

    public List<FeatureFlagDefinition> findAll() {
        return jdbc.query(DEFINITIONS + " ORDER BY f.flag_key", this::mapDefinition);
    }

    @Transactional
    public FeatureFlagDefinition save(FeatureFlagDefinition definition) {
        String key = definition.flagKey();
        jdbc.update("""
                INSERT INTO policy.feature_flag_definition
                (id, flag_key, name, description, flag_type, enabled, default_value_json,
                 variants_json, tags_json, owner, archived, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (flag_key) DO UPDATE SET
                    name = excluded.name, description = excluded.description, flag_type = excluded.flag_type,
                    enabled = excluded.enabled, default_value_json = excluded.default_value_json,
                    variants_json = excluded.variants_json, tags_json = excluded.tags_json, owner = excluded.owner,
                    archived = excluded.archived, updated_at = excluded.updated_at
                """,
                "ffd_" + java.util.UUID.randomUUID().toString().replace("-", ""),
                key, definition.name(), definition.description(), definition.flagType().name(), definition.enabled(),
                FeatureFlagPersistenceJson.toJson(definition.defaultValue()),
                FeatureFlagPersistenceJson.toJson(definition.variants()),
                FeatureFlagPersistenceJson.toJson(definition.tags()),
                definition.owner(), definition.archived(),
                Timestamp.from(definition.createdAt() != null ? definition.createdAt() : Instant.now()),
                Timestamp.from(definition.updatedAt() != null ? definition.updatedAt() : Instant.now()));
        removeRules(key);
        if (definition.targetingRules() != null) {
            definition.targetingRules().forEach(r -> insertRule(key, r.forStorage(key)));
        }
        return findByKey(key).orElseThrow();
    }

    @Transactional
    public FeatureFlagDefinition changeState(String flagKey, boolean enabled, boolean archive) {
        int changed = jdbc.update("""
                UPDATE policy.feature_flag_definition SET enabled = ?, archived = archived OR ?, updated_at = ?
                WHERE flag_key = ?
                """, enabled, archive, Timestamp.from(Instant.now()), flagKey);
        if (changed != 1) throw new IllegalArgumentException("Flag not found: " + flagKey);
        return findByKey(flagKey).orElseThrow();
    }

    @Transactional
    public boolean delete(String flagKey) {
        if (jdbc.update("DELETE FROM policy.feature_flag_definition WHERE flag_key = ?", flagKey) == 0) return false;
        removeRules(flagKey);
        return true;
    }

    private void lockDefinition(String flagKey) {
        if (jdbc.queryForList("SELECT id FROM policy.feature_flag_definition WHERE flag_key = ? FOR UPDATE",
                String.class, flagKey).isEmpty()) throw new IllegalArgumentException("Flag not found: " + flagKey);
    }

    @Transactional
    public FeatureFlagTargetingRule saveRule(String flagKey, FeatureFlagTargetingRule rule) {
        lockDefinition(flagKey);
        var stored = rule.forStorage(flagKey);
        insertRule(flagKey, stored);
        return stored;
    }

    private void insertRule(String flagKey, FeatureFlagTargetingRule rule) {
        jdbc.update("""
                INSERT INTO policy.feature_flag_targeting_rule
                (id, flag_key, rule_id, tenant_id, workspace_id, user_id, role, tier, percentage, priority, enabled, rule_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                ("fftr_" + java.util.UUID.randomUUID().toString().replace("-", "")),
                flagKey,
                rule.ruleId(),
                rule.tenantId(),
                rule.workspaceId(),
                rule.userId(),
                rule.role(),
                rule.tier(),
                rule.percentage(),
                rule.priority(),
                rule.enabled(),
                FeatureFlagPersistenceJson.toJson(rule),
                Timestamp.from(Instant.now()));
    }

    public List<FeatureFlagTargetingRule> findRules(String flagKey) {
        return jdbc.query(
                "SELECT rule_json FROM policy.feature_flag_targeting_rule WHERE flag_key = ? ORDER BY priority, created_at, id",
                (rs, rowNum) -> FeatureFlagPersistenceJson.fromJson(rs.getString("rule_json"), FeatureFlagTargetingRule.class),
                flagKey);
    }

    @Transactional
    public void clearRules(String flagKey) {
        lockDefinition(flagKey);
        removeRules(flagKey);
    }

    private void removeRules(String flagKey) {
        jdbc.update("DELETE FROM policy.feature_flag_targeting_rule WHERE flag_key = ?", flagKey);
    }

    private FeatureFlagDefinition mapDefinition(ResultSet rs, int rowNum) throws SQLException {
        String flagType = rs.getString("flag_type");
        Timestamp created = rs.getTimestamp("created_at");
        Timestamp updated = rs.getTimestamp("updated_at");
        return new FeatureFlagDefinition(
                rs.getString("flag_key"),
                rs.getString("name"),
                rs.getString("description"),
                flagType != null ? FeatureFlagType.valueOf(flagType) : FeatureFlagType.BOOLEAN,
                parseDefaultValue(rs.getString("default_value_json")),
                FeatureFlagPersistenceJson.fromJsonList(rs.getString("variants_json"), com.example.platform.policy.featureflag.domain.FeatureFlagVariant.class),
                List.copyOf(FeatureFlagPersistenceJson.fromJsonList(rs.getString("rules_json"), FeatureFlagTargetingRule.class)),
                rs.getBoolean("enabled"),
                rs.getString("owner"),
                FeatureFlagPersistenceJson.fromJsonList(rs.getString("tags_json"), String.class),
                created != null ? created.toInstant() : Instant.now(),
                updated != null ? updated.toInstant() : Instant.now(),
                rs.getBoolean("archived"));
    }

    private static Object parseDefaultValue(String json) {
        if (json == null || json.isBlank()) {
            return false;
        }
        return FeatureFlagPersistenceJson.fromJson(json, Object.class);
    }
}
