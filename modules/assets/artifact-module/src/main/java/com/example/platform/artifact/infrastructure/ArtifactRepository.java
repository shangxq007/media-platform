package com.example.platform.artifact.infrastructure;

import static com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT;
import static com.example.platform.typedschema.jooq.generated.artifacts.tables.ArtifactPin.ARTIFACT_PIN;
import static com.example.platform.typedschema.jooq.generated.artifacts.tables.ArtifactRelation.ARTIFACT_RELATION;
import static com.example.platform.typedschema.jooq.generated.artifacts.tables.ArtifactReplica.ARTIFACT_REPLICA;

import static com.example.platform.typedschema.jooq.generated.publication.tables.Delivery.DELIVERY;

import com.example.platform.artifact.domain.Artifact;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ArtifactReplicaBinding;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.artifact.domain.ArtifactStateMachine;
import com.example.platform.artifact.domain.ReplicaRole;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.StorageReplicaId;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

/**
 * GCR-2 (ARTIFACT_AUTHORITY_CONTRACT_V1): SOLE canonical Artifact persistence
 * adapter. artifact-module owns canonical Artifact identity/digest/replica rows
 * in the single V1 schema (artifact + artifact_replica). The storage-module
 * ArtifactRepository dual-writer is REPLACED by this adapter — storage keeps
 * only data-plane operations.
 */
@Repository
public class ArtifactRepository {

    /**
     * V18 ({@code artifact_media_authority_convergence}) adds {@code artifact.workspace_id}, backfills
     * it as {@code coalesce(nullif(project_id, ''), 'legacy')} and makes it {@code NOT NULL}. The
     * tracked jOOQ schema is intentionally a bounded identity subset (parity with the canonical
     * migration covers table identities and owner-idempotency keys, not every column), so the column
     * is written explicitly from the real project context — never synthesised. Same pattern as
     * {@link #existsInWorkspace}.
     */
    private static final org.jooq.Field<String> WORKSPACE_ID =
            org.jooq.impl.DSL.field(org.jooq.impl.DSL.name("workspace_id"), String.class);

    private final DSLContext dsl;

    public ArtifactRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public Artifact insert(Artifact artifact, String projectId, String renderJobId, String workspaceId) {
        dsl.insertInto(ARTIFACT)
                .columns(ARTIFACT.ID, ARTIFACT.TENANT_ID, ARTIFACT.PROJECT_ID, ARTIFACT.RENDER_JOB_ID,
                        ARTIFACT.CONTENT_DIGEST, ARTIFACT.BYTE_LENGTH, ARTIFACT.MEDIA_TYPE,
                        ARTIFACT.ARTIFACT_KIND, ARTIFACT.STATE, ARTIFACT.SCHEMA_VERSION,
                        ARTIFACT.CREATED_AT, ARTIFACT.TOMBSTONED_AT, WORKSPACE_ID)
                .values(artifact.artifactId().value(), artifact.tenantId(), projectId, renderJobId,
                        artifact.contentDigest().canonicalValue(), artifact.byteLength(),
                        artifact.mediaType().name(), artifact.artifactKind().name(),
                        artifact.state().name(), artifact.schemaVersion(),
                        toDb(artifact.createdAt()), null,
                        workspaceId == null ? workspaceIdFor(projectId) : workspaceId)
                .execute();
        return artifact;
    }

    /** Test/operational helper: insert a canonical row in an explicit state. */
    public void insertRaw(ArtifactId artifactId, String tenantId, ContentDigest digest, long byteLength,
            ArtifactMediaType mediaType, ArtifactKind kind, ArtifactState state, Instant tombstonedAt) {
        insertRaw(artifactId, tenantId, null, digest, byteLength, mediaType, kind, state, tombstonedAt);
    }

    /** Test/operational helper: insert a canonical row with an explicit project scope. */
    public void insertRaw(ArtifactId artifactId, String tenantId, String projectId, ContentDigest digest,
            long byteLength, ArtifactMediaType mediaType, ArtifactKind kind, ArtifactState state,
            Instant tombstonedAt) {
        dsl.insertInto(ARTIFACT)
                .columns(ARTIFACT.ID, ARTIFACT.TENANT_ID, ARTIFACT.PROJECT_ID, ARTIFACT.CONTENT_DIGEST,
                        ARTIFACT.BYTE_LENGTH, ARTIFACT.MEDIA_TYPE, ARTIFACT.ARTIFACT_KIND, ARTIFACT.STATE,
                        ARTIFACT.SCHEMA_VERSION, ARTIFACT.CREATED_AT, ARTIFACT.TOMBSTONED_AT,
                        WORKSPACE_ID)
                .values(artifactId.value(), tenantId, projectId, digest.canonicalValue(), byteLength,
                        mediaType.name(), kind.name(), state.name(), 1,
                        toDb(Instant.now()),
                        tombstonedAt == null ? null : toDb(tombstonedAt),
                        workspaceIdFor(projectId))
                .execute();
    }

    /** Canonical V18 derivation: the real project scope, or the migration's own {@code legacy} bucket. */
    static String workspaceIdFor(String projectId) {
        return projectId == null || projectId.isBlank() ? "legacy" : projectId;
    }

    public void insertReplica(ArtifactReplicaBinding binding) {
        dsl.insertInto(ARTIFACT_REPLICA)
                .columns(ARTIFACT_REPLICA.ARTIFACT_ID, ARTIFACT_REPLICA.REPLICA_ID,
                        ARTIFACT_REPLICA.PROVIDER_ID, ARTIFACT_REPLICA.STORAGE_OBJECT_ID,
                        ARTIFACT_REPLICA.REGION, ARTIFACT_REPLICA.ROLE, ARTIFACT_REPLICA.STATE,
                        ARTIFACT_REPLICA.CREATED_AT)
                .values(binding.artifactId().value(), binding.storageReplicaId().value(),
                        binding.providerId().value(), binding.storageObjectId().value(),
                        binding.region(), binding.replicaRole().name(), "ACTIVE", toDb(binding.createdAt()))
                .execute();
    }

    public Optional<Artifact> findById(String tenantId, ArtifactId artifactId) {
        return dsl.selectFrom(ARTIFACT)
                .where(ARTIFACT.ID.eq(artifactId.value()).and(ARTIFACT.TENANT_ID.eq(tenantId)))
                .fetchOptional(this::mapArtifact);
    }

    Optional<Artifact> findInWorkspace(String tenantId, String workspaceId, ArtifactId artifactId) {
        return dsl.selectFrom(ARTIFACT)
                .where(ARTIFACT.TENANT_ID.eq(tenantId))
                .and(ARTIFACT.ID.eq(artifactId.value()))
                .and(WORKSPACE_ID.eq(workspaceId))
                .fetchOptional(this::mapArtifact);
    }

    private Artifact mapArtifact(org.jooq.Record r) {
        return new Artifact(
                new ArtifactId(r.get(ARTIFACT.ID)), r.get(ARTIFACT.TENANT_ID),
                ContentDigest.sha256(r.get(ARTIFACT.CONTENT_DIGEST)), r.get(ARTIFACT.BYTE_LENGTH),
                ArtifactMediaType.valueOf(r.get(ARTIFACT.MEDIA_TYPE)),
                ArtifactKind.valueOf(r.get(ARTIFACT.ARTIFACT_KIND)),
                ArtifactState.valueOf(r.get(ARTIFACT.STATE)), r.get(ARTIFACT.SCHEMA_VERSION),
                r.get(ARTIFACT.CREATED_AT).toInstant(ZoneOffset.UTC));
    }

    public boolean existsInWorkspace(String tenantId, String workspaceId, ArtifactId artifactId) {
        return dsl.fetchExists(dsl.selectOne().from(ARTIFACT)
                .where(ARTIFACT.TENANT_ID.eq(tenantId))
                .and(ARTIFACT.ID.eq(artifactId.value()))
                .and(WORKSPACE_ID.eq(workspaceId)));
    }

    public List<Artifact> findByContentDigest(String tenantId, ContentDigest digest, int limit) {
        return dsl.selectFrom(ARTIFACT)
                .where(ARTIFACT.TENANT_ID.eq(tenantId)
                        .and(ARTIFACT.CONTENT_DIGEST.eq(digest.canonicalValue())))
                .limit(limit)
                .fetch(this::mapArtifact);
    }

    public List<ArtifactReplicaBinding> listReplicas(String tenantId, ArtifactId artifactId) {
        // GCR2-CORRECTION-V1 (ARTIFACT_QUERY_TENANT_ARGUMENT_IS_SEMANTIC_NOT_DECORATIVE_V1):
        // scope through canonical Artifact ownership — replica metadata must not be
        // observable cross-tenant.
        return dsl.selectFrom(ARTIFACT_REPLICA)
                .where(ARTIFACT_REPLICA.ARTIFACT_ID.eq(artifactId.value())
                        .and(ARTIFACT_REPLICA.STATE.eq("ACTIVE"))
                        .and(org.jooq.impl.DSL.exists(
                                dsl.selectOne()
                                        .from(ARTIFACT)
                                        .where(ARTIFACT.ID.eq(ARTIFACT_REPLICA.ARTIFACT_ID)
                                                .and(ARTIFACT.TENANT_ID.eq(tenantId))))))
                .fetch(r -> mapReplica(r, artifactId));
    }

    public Optional<ArtifactReplicaBinding> findReplica(String tenantId, ArtifactId artifactId, StorageReplicaId replicaId) {
        // GCR2-CORRECTION-V1: tenant-scoped through canonical Artifact ownership.
        return dsl.selectFrom(ARTIFACT_REPLICA)
                .where(ARTIFACT_REPLICA.ARTIFACT_ID.eq(artifactId.value())
                        .and(ARTIFACT_REPLICA.REPLICA_ID.eq(replicaId.value()))
                        .and(ARTIFACT_REPLICA.STATE.eq("ACTIVE"))
                        .and(org.jooq.impl.DSL.exists(
                                dsl.selectOne()
                                        .from(ARTIFACT)
                                        .where(ARTIFACT.ID.eq(ARTIFACT_REPLICA.ARTIFACT_ID)
                                                .and(ARTIFACT.TENANT_ID.eq(tenantId))))))
                .fetchOptional(r -> mapReplica(r, artifactId));
    }

    private ArtifactReplicaBinding mapReplica(org.jooq.Record r, ArtifactId artifactId) {
        return new ArtifactReplicaBinding(
                r.get(ARTIFACT_REPLICA.ARTIFACT_ID) + ":" + r.get(ARTIFACT_REPLICA.REPLICA_ID),
                artifactId,
                new StorageObjectId(r.get(ARTIFACT_REPLICA.STORAGE_OBJECT_ID)),
                new StorageReplicaId(r.get(ARTIFACT_REPLICA.REPLICA_ID)),
                new StorageProviderId(r.get(ARTIFACT_REPLICA.PROVIDER_ID)),
                ReplicaRole.valueOf(r.get(ARTIFACT_REPLICA.ROLE)),
                r.get(ARTIFACT_REPLICA.REGION) == null ? "default" : r.get(ARTIFACT_REPLICA.REGION),
                r.get(ARTIFACT_REPLICA.CREATED_AT).toInstant(ZoneOffset.UTC));
    }

    public long countReplicas(String tenantId, String artifactId) {
        requireTenantId(tenantId);
        return dsl.fetchCount(ARTIFACT_REPLICA.where(ARTIFACT_REPLICA.ARTIFACT_ID.eq(artifactId)
                .and(org.jooq.impl.DSL.exists(dsl.selectOne()
                        .from(ARTIFACT)
                        .where(ARTIFACT.ID.eq(ARTIFACT_REPLICA.ARTIFACT_ID)
                                .and(ARTIFACT.TENANT_ID.eq(tenantId)))))));
    }

    /** Only the immutable foreign key is relevant here. No delivery details leave this check. */
    public boolean hasDeliveryReference(String tenantId, String projectId, String id) {
        return dsl.fetchExists(ARTIFACT, inProject(tenantId, projectId).and(ARTIFACT.ID.eq(id))
                .and(deliveryReference()));
    }

    private static org.jooq.Condition deliveryReference() {
        return org.jooq.impl.DSL.exists(org.jooq.impl.DSL.selectOne().from(DELIVERY)
                .where(DELIVERY.TENANT_ID.eq(ARTIFACT.TENANT_ID))
                .and(DELIVERY.PROJECT_ID.eq(ARTIFACT.PROJECT_ID))
                .and(DELIVERY.SOURCE_RENDER_JOB_ID.eq(ARTIFACT.RENDER_JOB_ID))
                .and(DELIVERY.ARTIFACT_ID.eq(ARTIFACT.ID)));
    }

    private static org.jooq.Condition unreferenced(String id) {
        return deliveryReference().not()
                .andNotExists(org.jooq.impl.DSL.selectOne().from(ARTIFACT_PIN).where(ARTIFACT_PIN.ARTIFACT_ID.eq(id)))
                .andNotExists(org.jooq.impl.DSL.selectOne().from(ARTIFACT_RELATION)
                        .where(ARTIFACT_RELATION.SOURCE_ARTIFACT_ID.eq(id)
                                .or(ARTIFACT_RELATION.TARGET_ARTIFACT_ID.eq(id))));
    }

    private static String lockForDisposition(DSLContext tx, org.jooq.Condition scope) {
        // A stale transaction snapshot could miss a reference committed while we waited.
        if (tx.connectionResult(java.sql.Connection::getTransactionIsolation)
                != java.sql.Connection.TRANSACTION_READ_COMMITTED) {
            throw new IllegalStateException("Artifact disposition requires a fresh statement snapshot");
        }
        return tx.select(ARTIFACT.STATE).from(ARTIFACT).where(scope).forUpdate().fetchOne(ARTIFACT.STATE);
    }

    public boolean deleteReplica(String tenantId, String artifactId, String replicaId) {
        requireTenantId(tenantId);
        var owner = ARTIFACT.ID.eq(artifactId).and(ARTIFACT.TENANT_ID.eq(tenantId));
        return dsl.transactionResult(configuration -> {
            var tx = configuration.dsl();
            if (lockForDisposition(tx, owner) == null) {
                return false;
            }
            return tx.deleteFrom(ARTIFACT_REPLICA)
                    .where(ARTIFACT_REPLICA.ARTIFACT_ID.eq(artifactId))
                    .and(ARTIFACT_REPLICA.REPLICA_ID.eq(replicaId))
                    .andExists(tx.selectOne().from(ARTIFACT).where(owner).and(unreferenced(artifactId)))
                    .execute() == 1;
        });
    }

    public boolean exists(String tenantId, ArtifactId artifactId) {
        return dsl.fetchExists(ARTIFACT.where(ARTIFACT.ID.eq(artifactId.value())
                .and(ARTIFACT.TENANT_ID.eq(tenantId))));
    }

    public boolean markDeleting(String tenantId, String projectId, String artifactId, Instant now) {
        return transitionUnreferenced(tenantId, projectId, artifactId, ArtifactState.DELETING,
                ARTIFACT.TOMBSTONED_AT.isNull(), now);
    }

    public List<Artifact> findTombstonedBefore(String tenantId, String projectId, Instant cutoff) {
        return dsl.selectFrom(ARTIFACT).where(inProject(tenantId, projectId).and(expired(cutoff)))
                .fetch(this::mapArtifact);
    }

    public boolean markPurged(String tenantId, String projectId, String artifactId, Instant cutoff) {
        return transitionUnreferenced(tenantId, projectId, artifactId, ArtifactState.DELETED,
                expired(cutoff), Instant.now());
    }

    private static org.jooq.Condition expired(Instant cutoff) {
        return ARTIFACT.STATE.eq(ArtifactState.DELETING.name()).and(ARTIFACT.TOMBSTONED_AT.lt(toDb(cutoff)));
    }

    private static org.jooq.Condition inProject(String tenantId, String projectId) {
        requireTenantId(tenantId);
        if (projectId == null || projectId.isBlank() || "*".equals(projectId)) {
            throw new IllegalArgumentException("explicit projectId is required");
        }
        return ARTIFACT.TENANT_ID.eq(tenantId).and(ARTIFACT.PROJECT_ID.eq(projectId));
    }

    private boolean transitionUnreferenced(String tenantId, String projectId, String id,
            ArtifactState target, org.jooq.Condition eligible, Instant now) {
        var scope = inProject(tenantId, projectId).and(ARTIFACT.ID.eq(id)).and(eligible);
        return dsl.transactionResult(configuration -> {
            var tx = configuration.dsl();
            // Wait for foreign key writers. The next statement takes a fresh READ COMMITTED snapshot.
            var current = lockForDisposition(tx, scope);
            if (current == null || !ArtifactStateMachine.canTransition(ArtifactState.valueOf(current), target)) {
                return false;
            }
            return tx.update(ARTIFACT)
                    .set(ARTIFACT.STATE, target.name())
                    .set(ARTIFACT.TOMBSTONED_AT, toDb(now))
                    .where(scope)
                    .and(unreferenced(id))
                    .execute() == 1;
        });
    }

    private static void requireTenantId(String tenantId) {
        if (tenantId == null || tenantId.isBlank() || "*".equals(tenantId)) {
            throw new IllegalArgumentException("explicit tenantId is required");
        }
    }

    private static LocalDateTime toDb(java.time.Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
