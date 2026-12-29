package com.example.platform.artifact.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.artifact.app.ArtifactRelationRepository;
import com.example.platform.artifact.domain.ArtifactCommitRequest;
import com.example.platform.artifact.domain.ArtifactCommitRequest.ProvenanceEdgeDeclaration;
import com.example.platform.artifact.domain.ArtifactCommitResult;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ProvenanceRelationType;
import com.example.platform.artifact.domain.ProvenanceValidator;
import com.example.platform.artifact.domain.ReplicaRole;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.artifact.testutil.ArtifactSchemaFixture;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.StorageReplicaId;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** PLATFORM-ARTIFACT-COMMIT-001. Check the real workspace and edge columns after the full
 * controlled migration chain, including the constraints consolidated into canonical V1. */
class ArtifactCommitMigratedSchemaIntegrationTest extends PostgresTestContainerSupport {

    private static final String TENANT = "tenant-migrated-schema";
    private static final String PROJECT = "project-migrated-schema";
    private static final Instant NOW = Instant.parse("2026-09-26T00:00:00Z");
    private static final ContentDigest CHILD_DIGEST = ContentDigest.sha256("e".repeat(64));
    private static final ContentDigest PARENT_DIGEST = ContentDigest.sha256("f".repeat(64));
    private static final org.jooq.Field<String> WORKSPACE_ID =
            DSL.field(DSL.name("workspace_id"), String.class);

    private static DataSource dataSource;
    private static DSLContext dsl;
    private static JooqArtifactCommitService commitService;

    @BeforeAll
    static void useMigratedDatabase() {
        dataSource = createDataSource();
        dsl = ArtifactSchemaFixture.migrated(dataSource);
        assertThat(dsl.fetchOne("""
                select is_nullable from information_schema.columns
                where table_schema='artifacts' and table_name='artifact' and column_name='workspace_id'
                """).get(0, String.class)).isEqualTo("NO");
        assertThat(dsl.fetchOne("""
                select character_maximum_length from information_schema.columns
                where table_schema='artifacts' and table_name='artifact_relation' and column_name='id'
                """).get(0, Integer.class)).isEqualTo(64);
        commitService = new JooqArtifactCommitService(
                new ArtifactRepository(dsl), new ArtifactRelationRepository(dsl), dsl);
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }

    private static ArtifactCommitRequest request(
            String artifactId, ContentDigest digest, String idempotencyKey,
            List<ProvenanceEdgeDeclaration> declarations) {
        return new ArtifactCommitRequest(
                new ArtifactId(artifactId),
                TENANT,
                digest,
                8192L,
                ArtifactMediaType.IMAGE,
                ArtifactKind.DERIVED_MEDIA,
                1,
                new StorageObjectId("obj-" + artifactId),
                new StorageReplicaId("rep-" + artifactId),
                new StorageProviderId("local-object-store"),
                ReplicaRole.PRIMARY,
                "local",
                idempotencyKey,
                declarations,
                NOW,
                NOW,
                null,
                PROJECT);
    }

    @Test
    void canonicalCommitSatisfiesMigratedNotNulWorkspaceIdAndFitsRelationId() {
        // Exactly the identity shapes that blocked COVER-PROVIDER-001-CONTINUE-5: a canonical
        // art-<uuid> parent (40 chars) and a derived image child ("art-cover-" + uuid, 46 chars).
        String parentId = "art-" + UUID.randomUUID();
        String childId = "art-cover-" + UUID.randomUUID();
        assertThat(parentId).hasSize(40);
        assertThat(childId).hasSize(46);

        commitService.commit(request(parentId, PARENT_DIGEST, "migrated-key-parent", List.of()));
        ArtifactCommitResult result = commitService.commit(request(childId, CHILD_DIGEST,
                "migrated-key-child",
                List.of(new ProvenanceEdgeDeclaration(
                        new ArtifactId(parentId),
                        ProvenanceRelationType.GENERATED_FROM,
                        "artifact-commit:migrated-schema@1",
                        1,
                        "attempt-migrated",
                        CHILD_DIGEST.canonicalValue(),
                        PARENT_DIGEST.canonicalValue()))));

        // D4: the migrated NOT NULL workspace_id carries the real project scope.
        assertThat(dsl.select(WORKSPACE_ID).from(org.jooq.impl.DSL.table("artifacts.artifact"))
                .where(DSL.field(DSL.name("id"), String.class).eq(childId))
                .fetchOne(WORKSPACE_ID)).isEqualTo(PROJECT);

        // D7: the real-identity edge is persisted with a bounded, canonical identity.
        assertThat(result.provenanceEdges()).hasSize(1);
        String edgeId = result.provenanceEdges().get(0).edgeId();
        assertThat(edgeId).hasSize(64).matches("[0-9a-f]{64}")
                .isEqualTo(ProvenanceValidator.canonicalEdgeId(
                        new ArtifactId(childId), new ArtifactId(parentId)));
        assertThat(dsl.fetchCount(org.jooq.impl.DSL.table("artifacts.artifact_relation"),
                DSL.field(DSL.name("id"), String.class).eq(edgeId)
                        .and(DSL.field(DSL.name("source_artifact_id"), String.class).eq(childId))
                        .and(DSL.field(DSL.name("target_artifact_id"), String.class).eq(parentId))
                        .and(DSL.field(DSL.name("relation_type"), String.class).eq("GENERATED_FROM"))))
                .isOne();
        // The former concatenation identity could not have fit the landed column for these ids.
        assertThat(childId.length() + 1 + parentId.length()).isGreaterThan(64);
    }
}
