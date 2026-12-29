package com.example.platform.artifact.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.artifact.infrastructure.ArtifactGcProperties;
import com.example.platform.artifact.infrastructure.ArtifactPinRepository;
import com.example.platform.artifact.infrastructure.ArtifactRepository;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.artifact.testutil.ArtifactSchemaFixture;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.time.Instant;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * GCR-2: Artifact GC respects historical pin protection — pinned artifacts are
 * never purged (HISTORICAL_PIN_GC_BYPASS_COUNT = 0).
 */
class ArtifactGcServiceTest extends PostgresTestContainerSupport {

    private static final String TENANT = "t1";
    private static final String PROJECT = "prj_1";

    private static DataSource dataSource;
    private static DSLContext dsl;

    private ArtifactRepository artifactRepository;
    private ArtifactPinRepository pinRepository;
    private ArtifactGcService gcService;

    @BeforeAll
    static void createDataSourceFixture() {
        dataSource = createDataSource();
        dsl = ArtifactSchemaFixture.migrated(dataSource);
        ArtifactSchemaFixture.seedRevision(dsl, TENANT, PROJECT, "trev_1");
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }
    @BeforeEach
    void setUp() {
        dsl.execute("TRUNCATE TABLE artifacts.artifact_pin CASCADE");
        dsl.execute("TRUNCATE TABLE artifacts.artifact_replica CASCADE");
        dsl.execute("TRUNCATE TABLE artifacts.artifact CASCADE");

        artifactRepository = new ArtifactRepository(dsl);
        pinRepository = new ArtifactPinRepository(dsl);
        com.example.platform.artifact.app.ArtifactCatalogRepository catalogRepo =
                new com.example.platform.artifact.app.ArtifactCatalogRepository(dsl);
        com.example.platform.artifact.app.ArtifactRelationRepository relationRepo =
                new com.example.platform.artifact.app.ArtifactRelationRepository(dsl);
        ArtifactCatalogService catalog =
                new ArtifactCatalogService(catalogRepo, relationRepo);
        ArtifactLifecycleService lifecycle = new ArtifactLifecycleService(
                catalog, artifactRepository, pinRepository);
        AuditPort auditPort = mock(AuditPort.class);
        ArtifactGcProperties props = new ArtifactGcProperties();
        props.setRetentionDays(1);
        props.setBatchSize(10);
        gcService = new ArtifactGcService(artifactRepository, lifecycle, props, auditPort);
    }

    private void insertTombstonedArtifact(String id, String projectId, Instant tombstonedAt) {
        artifactRepository.insertRaw(new ArtifactId(id), TENANT, projectId,
                ContentDigest.sha256("a".repeat(64)),
                10L, ArtifactMediaType.VIDEO, ArtifactKind.RENDER_MASTER, ArtifactState.DELETING,
                tombstonedAt);
    }

    @Test
    void purgesOldUnpinnedTombstonedArtifacts() {
        insertTombstonedArtifact("art_gc1", PROJECT, Instant.now().minusSeconds(86400 * 10));

        ArtifactGcService.GcResult result = gcService.runGc(TENANT, PROJECT, 1, false, 10);
        assertEquals(1, result.purged());
        assertEquals(0, result.failed());
        // Logical purge marks the canonical Artifact DELETED (row remains as history).
        assertTrue(artifactRepository.findById(TENANT, new ArtifactId("art_gc1"))
                .map(a -> a.state() == ArtifactState.DELETED).orElse(false));
    }

    @Test
    void skipsPinnedArtifacts() {
        insertTombstonedArtifact("art_pinned", PROJECT, Instant.now().minusSeconds(86400 * 10));
        // Historical pre-existing reference, not a new pin against a tombstoned source.
        dsl.execute("""
                insert into artifacts.artifact_pin(pin_id, tenant_id, revision_id, project_id,
                    artifact_id, content_digest, pinned_at) values ('pin_1',?,'trev_1',?,'art_pinned',?,now())
                """, TENANT, PROJECT, "a".repeat(64));
        assertFalse(artifactRepository.markPurged(TENANT, PROJECT, "art_pinned", Instant.now()));

        ArtifactGcService.GcResult result = gcService.runGc(TENANT, PROJECT, 1, false, 10);
        assertEquals(0, result.purged());
        assertEquals(1, result.skipped());
        // Pinned artifact must remain present (not deleted).
        assertEquals(ArtifactState.DELETING,
                artifactRepository.findById(TENANT, new ArtifactId("art_pinned")).orElseThrow().state());
        assertTrue(pinRepository.isPinned(TENANT, "art_pinned"));
    }

    @Test
    void failureReportsDoNotReturnExceptionDetails() {
        insertTombstonedArtifact("art_error", PROJECT, Instant.now().minusSeconds(86400 * 10));
        var failing = mock(ArtifactLifecycleService.class);
        org.mockito.Mockito.when(failing.deleteCheck(TENANT, PROJECT, "art_error"))
                .thenThrow(new IllegalStateException("internal-error-marker"));
        var result = new ArtifactGcService(artifactRepository, failing, new ArtifactGcProperties(), null)
                .runGc(TENANT, PROJECT, 1, false, 10);
        assertEquals(1, result.failed());
        assertEquals(0, result.purged());
        assertEquals(java.util.List.of("art_error: purge failed"), result.errors());
        assertEquals(java.util.List.of("FAILED art_error"), result.actions());
        assertEquals(ArtifactState.DELETING,
                artifactRepository.findById(TENANT, new ArtifactId("art_error")).orElseThrow().state());
    }

    @Test
    void keepsYoungTombstonedArtifacts() {
        insertTombstonedArtifact("art_young", PROJECT, Instant.now().minusSeconds(60));

        ArtifactGcService.GcResult result = gcService.runGc(TENANT, PROJECT, 1, false, 10);
        // Young tombstoned artifact is outside the retention window: not a GC candidate.
        assertEquals(0, result.purged());
        assertEquals(0, result.scanned());
        assertTrue(artifactRepository.findById(TENANT, new ArtifactId("art_young"))
                .map(a -> a.state() == ArtifactState.DELETING).orElse(false));
    }

    @Test
    void gcIsScopedToTheAuthorizedProject() {
        insertTombstonedArtifact("art_a", PROJECT, Instant.now().minusSeconds(86400 * 10));
        insertTombstonedArtifact("art_b", "prj_other", Instant.now().minusSeconds(86400 * 10));

        ArtifactGcService.GcResult result = gcService.runGc(TENANT, PROJECT, 1, false, 10);

        assertEquals(1, result.purged());
        assertEquals(1, result.scanned());
        assertTrue(artifactRepository.findById(TENANT, new ArtifactId("art_a"))
                .map(a -> a.state() == ArtifactState.DELETED).orElse(false));
        // A different project's tombstone is never touched by this project's GC run.
        assertTrue(artifactRepository.findById(TENANT, new ArtifactId("art_b"))
                .map(a -> a.state() == ArtifactState.DELETING).orElse(false));
    }
}
