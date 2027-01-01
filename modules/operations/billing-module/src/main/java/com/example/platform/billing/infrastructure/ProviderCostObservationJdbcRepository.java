package com.example.platform.billing.infrastructure;

import com.example.platform.usage.api.CanonicalActorRef;
import com.example.platform.billing.usage.CostType;
import com.example.platform.usage.api.OperationRef;
import com.example.platform.billing.usage.ProviderCostObservation;
import com.example.platform.usage.api.ProviderRef;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * JdbcTemplate persistence for the canonical {@link ProviderCostObservation}.
 *
 * <p>Idempotency is enforced at the persistence level via
 * {@code INSERT ... ON CONFLICT (idempotency_key) DO NOTHING RETURNING *}.
 * A conflict can return only the same tenant's matching stored fact.</p>
 */
@Repository
public class ProviderCostObservationJdbcRepository {

    private final JdbcTemplate jdbc;

    public ProviderCostObservationJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Persists a provider cost observation idempotently.
     *
     * @param observation the canonical provider cost observation
     * @return the effective persisted observation (inserted or pre-existing)
     */
    public ProviderCostObservation insert(ProviderCostObservation observation) {
        observation.validateForInsert();
        var inserted = jdbc.query("""
                INSERT INTO billing.provider_cost_observation (
                    id, tenant_id, project_id, actor_type, actor_ref,
                    operation_ref, execution_ref, provider_ref, capability,
                    amount_minor, currency_code, cost_type, source, observed_at,
                    usage_record_id, idempotency_key
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (idempotency_key) DO NOTHING RETURNING *
                """, this::mapRow,
                observation.observationId(),
                observation.tenantId(),
                observation.projectId(),
                observation.actorRef() != null ? observation.actorRef().actorType() : null,
                observation.actorRef() != null ? observation.actorRef().actorId() : null,
                observation.operationRef().operationId(),
                observation.executionRef(),
                observation.providerRef().providerId(),
                observation.capability(),
                observation.amountMinor(),
                observation.currencyCode(),
                observation.costType().name(),
                observation.source(),
                Timestamp.from(observation.observedAt()),
                observation.usageRecordId(),
                observation.idempotencyKey());

        if (!inserted.isEmpty()) return inserted.getFirst();
        var saved = findByIdempotencyKey(observation.tenantId(), observation.idempotencyKey())
                .orElseThrow(() -> new IllegalStateException("Cost key is unavailable in tenant"));
        // V1 stores the logical operation and optional execution, with no separate attempt column.
        var expected = new ProviderCostObservation(saved.observationId(), observation.tenantId(),
                observation.projectId(), observation.actorRef(), OperationRef.of(observation.operationRef().operationId()),
                observation.executionRef(), observation.providerRef(), observation.capability(),
                observation.amountMinor(), observation.currencyCode(), observation.costType(), observation.source(),
                observation.observedAt().plusNanos(500).truncatedTo(java.time.temporal.ChronoUnit.MICROS),
                observation.usageRecordId(), observation.idempotencyKey());
        if (!saved.equals(expected)) throw new IllegalStateException("Cost key reused with different facts");
        return saved;
    }

    public Optional<ProviderCostObservation> findByIdempotencyKey(String tenantId, String key) {
        return jdbc.query("""
                SELECT * FROM billing.provider_cost_observation WHERE tenant_id = ? AND idempotency_key = ?
                """, this::mapRow, tenantId, key).stream().findFirst();
    }

    /** Tenant-constrained query — never returns rows from another tenant. */
    public List<ProviderCostObservation> findByTenant(String tenantId) {
        return jdbc.query(
                "SELECT * FROM billing.provider_cost_observation WHERE tenant_id = ? ORDER BY observed_at",
                this::mapRow, tenantId);
    }

    public List<ProviderCostObservation> findByOperationRef(String tenantId, String operationRef) {
        return jdbc.query(
                "SELECT * FROM billing.provider_cost_observation WHERE tenant_id = ? AND operation_ref = ? ORDER BY observed_at",
                this::mapRow, tenantId, operationRef);
    }

    /** Finds cost observations linked to a specific usage record (cost↔usage correlation). */
    public List<ProviderCostObservation> findByUsageRecordId(String tenantId, String usageRecordId) {
        return jdbc.query(
                "SELECT * FROM billing.provider_cost_observation WHERE tenant_id = ? AND usage_record_id = ? ORDER BY observed_at",
                this::mapRow, tenantId, usageRecordId);
    }

    private ProviderCostObservation mapRow(ResultSet rs, int rowNum) throws SQLException {
        CanonicalActorRef actorRef = null;
        String actorType = rs.getString("actor_type");
        String actorId = rs.getString("actor_ref");
        if (actorId != null) {
            actorRef = new CanonicalActorRef(actorId, actorType);
        }

        OperationRef operationRef = OperationRef.of(rs.getString("operation_ref"));
        ProviderRef providerRef = new ProviderRef(rs.getString("provider_ref"));

        CostType costType = CostType.valueOf(rs.getString("cost_type"));

        return new ProviderCostObservation(
                rs.getString("id"),
                rs.getString("tenant_id"),
                rs.getString("project_id"),
                actorRef,
                operationRef,
                rs.getString("execution_ref"),
                providerRef,
                rs.getString("capability"),
                rs.getBigDecimal("amount_minor"),
                rs.getString("currency_code"),
                costType,
                rs.getString("source"),
                rs.getTimestamp("observed_at").toInstant(),
                rs.getString("usage_record_id"),
                rs.getString("idempotency_key"));
    }
}
