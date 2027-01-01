package com.example.platform.timeline.adapter;

import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshot;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotId;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotJsonCodec;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotStore;
import java.util.Objects;
import java.util.Optional;
import org.jooq.DSLContext;

/**
 * ROADMAP20 final implementation: DURABLE Effect semantic snapshot store —
 * immutable rows in the EXISTING {@code timeline_snapshot} table (V1-only
 * Flyway governance; Effect rows use the {@code esnap_} prefix; zero new
 * migrations).
 *
 * <p>Ownership (B4, EFFECT_SEMANTIC_SNAPSHOT_HAS_EXPLICIT_OWNERSHIP_V1):
 * every row is bound to (project_id, tenant_id). {@code storeTx} writes the
 * explicit tenant (never null); {@code findById} resolves ONLY within the
 * supplied (projectId, tenantId) — cross-project / cross-tenant authority is
 * impossible (CROSS_PROJECT_SNAPSHOT_AUTHORITY_IS_FORBIDDEN_V1,
 * CROSS_TENANT_SNAPSHOT_AUTHORITY_IS_FORBIDDEN_V1).
 *
 * <p>Corruption (CORRUPT_AUTHORITATIVE_EFFECT_SNAPSHOT_FAILS_CLOSED_V1): an
 * existing esnap_ row is validated by FULL deserialization — id match,
 * recomputed digest, supported contract, embedded definition digests. Partial
 * JSON field extraction is never authority. A row that cannot be decoded or
 * verified THROWS — no idempotent-success, no overwrite, no skip.
 *
 * <p>The non-transactional {@link #store} convenience is NOT a production
 * path: it throws (production writes MUST use {@link #storeTx} inside the
 * revision's physical transaction with explicit ownership).
 */
public final class JdbcEffectSemanticSnapshotStore implements EffectSemanticSnapshotStore {

    public static final String ID_PREFIX = "esnap_";

    private final DSLContext dsl;

    public JdbcEffectSemanticSnapshotStore(DSLContext dsl) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
    }

    @Override
    public void store(EffectSemanticSnapshot snapshot) {
        // Production convenience ownership is forbidden (§22): the single-arg
        // constructor previously defaulted to a hardcoded "esnap" project —
        // that ambiguous ownership model is removed. Durable writes MUST flow
        // through storeTx(tx, projectId, tenantId, snapshot).
        throw new UnsupportedOperationException(
                "JdbcEffectSemanticSnapshotStore.store(): production writes MUST use "
                        + "storeTx(tx, projectId, tenantId, snapshot) with explicit ownership "
                        + "inside the canonical revision's physical transaction");
    }

    @Override
    public void storeTx(org.jooq.DSLContext tx, String projectId, String tenantId,
                        EffectSemanticSnapshot snapshot) {
        Objects.requireNonNull(tx, "tx");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(snapshot, "snapshot");
        String id = snapshot.id().value();
        // B4/SC1-SC5 + §34: existing row is validated by FULL deserialization
        // AND ownership — never partial field extraction, never null-digest
        // idempotent success, never cross-project/tenant id reuse.
        org.jooq.Record existingRec = tx.fetchOne(
                "select project_id, tenant_id, id, schema_version, payload_json from timeline.timeline_snapshot where id = ?", id);
        if (existingRec != null) {
            String storedProject = existingRec.get(0, String.class);
            String storedTenant = existingRec.get(1, String.class);
            if (!Objects.equals(storedProject, projectId)
                    || !Objects.equals(storedTenant, tenantId)) {
                throw new IllegalStateException(
                        "CROSS_OWNERSHIP_EFFECT_SNAPSHOT_ATTACHMENT_FORBIDDEN_V1 (SC8/SC9): esnap_ '"
                                + id + "' already bound to (" + storedProject + ", " + storedTenant
                                + ") — requested (" + projectId + ", " + tenantId
                                + ") FAILS CLOSED");
            }
            EffectSemanticSnapshot existing = verifiedRow(existingRec);
            if (!existing.contentDigest().equals(snapshot.contentDigest())) {
                throw new IllegalArgumentException(
                        "EFFECT_SEMANTIC_SNAPSHOT_IMMUTABLE (BI4/SC7): snapshot id '" + id
                                + "' already stored with different semantic content");
            }
            return; // idempotent for EXACT identical content (SC6)
        }
        tx.execute(
                "insert into timeline.timeline_snapshot "
                        + "(id, project_id, tenant_id, payload_json, schema_version, created_at) "
                        + "values (?, ?, ?, ?, ?, now())",
                id, projectId, tenantId, EffectSemanticSnapshotJsonCodec.serialize(snapshot),
                snapshot.semanticContractVersion().value());
    }

    /** SC1-SC5. Read, replay and definition registration share one row check.
     * The codec verifies both the snapshot and every embedded definition digest. */
    static EffectSemanticSnapshot verifiedRow(org.jooq.Record row) {
        EffectSemanticSnapshot snapshot;
        try {
            snapshot = EffectSemanticSnapshotJsonCodec.deserialize(row.get("payload_json", String.class));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(
                    "CORRUPT_AUTHORITATIVE_EFFECT_SNAPSHOT_FAILS_CLOSED_V1: invalid stored snapshot", e);
        }
        if (!snapshot.id().value().equals(row.get("id", String.class))
                || !snapshot.semanticContractVersion().value().equals(row.get("schema_version", String.class))) {
            throw new IllegalStateException(
                    "CORRUPT_AUTHORITATIVE_EFFECT_SNAPSHOT_FAILS_CLOSED_V1: row id or version mismatch (SC4/SC5)");
        }
        return snapshot;
    }

    @Override
    public Optional<EffectSemanticSnapshot> findById(String projectId, String tenantId,
                                                     EffectSemanticSnapshotId id) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(tenantId, "tenantId");
        return dsl.fetchOptional(
                "select id, schema_version, payload_json from timeline.timeline_snapshot "
                        + "where id = ? and project_id = ? and tenant_id = ?",
                id.value(), projectId, tenantId).map(JdbcEffectSemanticSnapshotStore::verifiedRow);
    }
}
