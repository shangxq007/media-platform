package com.example.platform.entitlement.infrastructure;

import com.example.platform.entitlement.domain.EntitlementCommandResult;
import com.example.platform.entitlement.domain.EntitlementGrantCommand;
import com.example.platform.entitlement.domain.EntitlementGrantView;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Durable idempotency claim and transition audit subordinate to EntitlementService. */
@Repository
public class EntitlementCommandAuditRepository {
    private final JdbcTemplate jdbc;

    public EntitlementCommandAuditRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Receipt(EntitlementCommandResult result, Instant createdAt, boolean replayed) {}

    // Frame the caller's facts. A generated allocation ID and an omitted start are not retry inputs.
    public String fingerprint(EntitlementGrantCommand command, long amount, Instant requestedStart) {
        return EntitlementPersistenceJson.toJson(new Object[] {
                command.commandType(), command.principal(), amount > 0 ? null : command.grantId(),
                command.bundleCode(), command.quotaProfileCode(), command.sourceType(), command.sourceRef(),
                requestedStart, command.expiresAt(), command.expectedVersion(), amount, command.actor(), command.reason()
        });
    }

    public boolean claim(String commandId, EntitlementGrantCommand command, String fingerprint, Instant now) {
        return jdbc.update("""
                INSERT INTO entitlement.entitlement_command_audit
                    (id, tenant_id, principal_type, principal_id, idempotency_key,
                     command_type, payload_fingerprint, actor, reason, trace_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, idempotency_key) DO NOTHING
                """, commandId, command.principal().tenantId(), command.principal().principalType().name(),
                command.principal().principalId(), command.idempotencyKey(), command.commandType().name(),
                fingerprint, command.actor(), command.reason(), command.traceId(),
                Timestamp.from(now)) == 1;
    }

    public Receipt replay(EntitlementGrantCommand command, String fingerprint, boolean pooled) {
        List<Receipt> rows = jdbc.query("""
                SELECT id, payload_fingerprint, result_snapshot, created_at, actor, reason
                FROM entitlement.entitlement_command_audit WHERE tenant_id = ? AND idempotency_key = ?
                """, (rs, row) -> {
                    String stored = rs.getString("payload_fingerprint");
                    // Old pool allocations never persisted an amount. Never infer one from a zero row.
                    boolean legacy = !pooled && stored.equals(command.fingerprint())
                            && stored.chars().filter(c -> c == '|').count() == 12
                            && command.actor().equals(rs.getString("actor"))
                            && command.reason().equals(rs.getString("reason"));
                    if (!fingerprint.equals(stored) && !legacy) {
                        if (pooled || command.principal().workspaceId() != null) {
                            throw new com.example.platform.shared.web.PlatformException(
                                    com.example.platform.shared.web.CommonErrorCode.CONFLICT,
                                    "Workspace command key used with different inputs");
                        }
                        throw new IllegalStateException(
                                "Idempotency key reused with different entitlement command payload");
                    }
                    String snapshot = rs.getString("result_snapshot");
                    if (snapshot == null) throw new IllegalStateException("Entitlement command has no committed result");
                    var result = new EntitlementCommandResult(rs.getString("id"),
                            EntitlementPersistenceJson.fromJson(snapshot, EntitlementGrantView.class));
                    return new Receipt(result, rs.getTimestamp("created_at").toInstant(), true);
                }, command.principal().tenantId(), command.idempotencyKey());
        if (rows.size() != 1) throw new IllegalStateException("Entitlement command claim not found");
        return rows.get(0);
    }

    public void complete(String commandId, EntitlementGrantView result, Instant completedAt) {
        int updated = jdbc.update("""
                UPDATE entitlement.entitlement_command_audit SET result_snapshot = ?, completed_at = ?
                WHERE id = ? AND result_snapshot IS NULL
                """, EntitlementPersistenceJson.toJson(result), Timestamp.from(completedAt), commandId);
        if (updated != 1) throw new IllegalStateException("Entitlement command audit completion failed");
    }
}
