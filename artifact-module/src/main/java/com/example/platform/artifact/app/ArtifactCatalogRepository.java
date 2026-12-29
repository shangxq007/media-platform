package com.example.platform.artifact.app;

import static com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT;

import com.example.platform.artifact.domain.ArtifactCatalogEntry;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.artifact.domain.ArtifactStatus;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

/**
 * GCR-2 (ARTIFACT_AUTHORITY_CONTRACT_V1 C6/C16): ArtifactCatalogEntry is a
 * READ/PROJECTION ONLY repository over the canonical {@code artifact} table.
 *
 * <p>The canonical Artifact identity/digest/replica truth is owned by
 * artifact-module's {@code ArtifactRepository} + {@code ArtifactCommitService}
 * (single write authority). This repository performs NO canonical writes:
 * catalog rebuild/delete cannot mutate canonical Artifact identity, and no
 * canonical mutation routes through the catalog. Storage URI is a projection
 * field (physical replica location), never identity.</p>
 */
@Repository
public class ArtifactCatalogRepository {

    private final DSLContext dsl;

    public ArtifactCatalogRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    private ArtifactCatalogEntry toEntry(org.jooq.Record r) {
        return new ArtifactCatalogEntry(
                r.get(ARTIFACT.ID),
                r.get(ARTIFACT.RENDER_JOB_ID),
                r.get(ARTIFACT.PROJECT_ID),
                r.get(ARTIFACT.MEDIA_TYPE),
                null,
                null,
                r.get(ARTIFACT.BYTE_LENGTH),
                r.get(ARTIFACT.CONTENT_DIGEST),
                statusFrom(r.get(ARTIFACT.STATE)),
                toInstant(r.get(ARTIFACT.TOMBSTONED_AT)),
                toInstant(r.get(ARTIFACT.CREATED_AT)));
    }

    public Optional<ArtifactCatalogEntry> findById(String tenantId, String id) {
        requireTenantId(tenantId);
        return dsl.selectFrom(ARTIFACT)
                .where(ARTIFACT.ID.eq(id).and(ARTIFACT.TENANT_ID.eq(tenantId)))
                .fetchOptional()
                .map(this::toEntry);
    }

    /**
     * PROJECT-SCOPED lookup: the Artifact must belong to the addressed project.
     *
     * <p>AUTH-ARTIFACT-BOUNDARY-FIX-002: the project a caller was authorized against
     * must be bound to the Artifact actually addressed, otherwise an actor
     * authorized for project A could read/mutate project B's Artifacts within the
     * same tenant (cross-project IDOR). An Artifact outside the project is treated
     * as absent (fail closed, non-disclosing).</p>
     */
    public Optional<ArtifactCatalogEntry> findByIdAndProject(String tenantId, String projectId, String id) {
        return dsl.selectFrom(ARTIFACT)
                .where(inProject(tenantId, projectId, id))
                .fetchOptional()
                .map(this::toEntry);
    }

    private static Condition inProject(String tenantId, String projectId, String id) {
        return inProject(tenantId, projectId).and(ARTIFACT.ID.eq(id));
    }

    private static Condition inProject(String tenantId, String projectId) {
        requireTenantId(tenantId);
        requireProjectId(projectId);
        return ARTIFACT.TENANT_ID.eq(tenantId).and(ARTIFACT.PROJECT_ID.eq(projectId));
    }

    // The generic catalog maps REGISTERING to ACTIVE. Observation requires raw AVAILABLE.
    Optional<ArtifactCatalogEntry> observationSource(String tenantId, String projectId, String id) {
        return dsl.selectFrom(ARTIFACT)
                .where(inProject(tenantId, projectId, id).and(ARTIFACT.STATE.eq(ArtifactState.AVAILABLE.name())))
                .fetchOptional()
                .map(this::toEntry);
    }

    java.util.Map<String, String> confirmObservationPins(String tenant, String project,
                                                         java.util.Map<String, String> requested) {
        requireTenantId(tenant);
        requireProjectId(project);
        if (requested.isEmpty()) return java.util.Map.of();
        if (requested.size() > 200) throw new IllegalArgumentException("Source window exceeded");
        var available = dsl.select(ARTIFACT.ID, ARTIFACT.CONTENT_DIGEST).from(ARTIFACT)
                .where(ARTIFACT.TENANT_ID.eq(tenant), ARTIFACT.PROJECT_ID.eq(project),
                        ARTIFACT.ID.in(requested.keySet()), ARTIFACT.STATE.eq(ArtifactState.AVAILABLE.name()),
                        ARTIFACT.TOMBSTONED_AT.isNull())
                .fetchMap(ARTIFACT.ID, ARTIFACT.CONTENT_DIGEST);
        if (!requested.equals(available)) throw new IllegalStateException("Source window changed");
        return java.util.Map.copyOf(available);
    }

    Optional<ArtifactCatalogEntry> lockObservationSource(String tenant, String project, String id, String digest) {
        if (digest == null || !digest.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid digest");
        return dsl.selectFrom(ARTIFACT)
                .where(inProject(tenant, project, id).and(ARTIFACT.STATE.eq(ArtifactState.AVAILABLE.name()))
                        .and(ARTIFACT.CONTENT_DIGEST.eq(digest)).and(ARTIFACT.TOMBSTONED_AT.isNull()))
                .forShare().fetchOptional().map(this::toEntry);
    }

    int countInProject(String tenantId, String projectId) {
        return dsl.fetchCount(ARTIFACT, inProject(tenantId, projectId));
    }

    private static ArtifactStatus statusFrom(String state) {
        if (state == null) {
            return ArtifactStatus.ACTIVE;
        }
        return switch (state) {
            case "DELETING", "DELETED", "QUARANTINED", "FAILED" -> ArtifactStatus.TOMBSTONED;
            default -> ArtifactStatus.ACTIVE;
        };
    }

    private static java.time.Instant toInstant(LocalDateTime ts) {
        return ts == null ? null : ts.toInstant(ZoneOffset.UTC);
    }

    private static void requireTenantId(String tenantId) {
        if (tenantId == null || tenantId.isBlank() || "*".equals(tenantId)) {
            throw new IllegalArgumentException("explicit tenantId is required");
        }
    }

    private static void requireProjectId(String projectId) {
        if (projectId == null || projectId.isBlank() || "*".equals(projectId)) {
            throw new IllegalArgumentException("explicit projectId is required");
        }
    }
}
