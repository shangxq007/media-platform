package com.example.platform.artifact.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.artifact.infrastructure.ArtifactPinRepository;
import com.example.platform.artifact.infrastructure.ArtifactRepository;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.artifact.testutil.ArtifactSchemaFixture;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.PlatformException;
import java.time.Instant;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;


/**
 * GCR-2 TEST GROUPS R + S — historical reproducibility protection and
 * catalog/storage separation.
 *
 * R1 pinned Artifact logical delete → REJECT
 * R2 pinned last usable replica delete → REJECT
 * R3 pinned multi-replica delete → conservative REJECT (documented policy)
 * S2 catalog projection rebuild/delete does not mutate canonical Artifact
 */
class ArtifactPinProtectionTest extends PostgresTestContainerSupport {

    private static DataSource dataSource;
    private static DSLContext dsl;

    private ArtifactRepository artifactRepository;
    private ArtifactPinRepository pinRepository;
    private ArtifactLifecycleService lifecycleService;

    private static final String TENANT = "tenant-r1";
    private static final String ARTIFACT_ID = "art-hist-1";
    private static final ContentDigest DIGEST = ContentDigest.sha256("a".repeat(64));

    @BeforeAll
    static void createDataSourceFixture() {
        dataSource = createDataSource();
        dsl = ArtifactSchemaFixture.migrated(dataSource);
        ArtifactSchemaFixture.seedRevision(dsl, TENANT, "proj-1", "trev-hist-1");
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
        ArtifactCatalogRepository catalogRepo = new ArtifactCatalogRepository(dsl);
        ArtifactRelationRepository relationRepo = new ArtifactRelationRepository(dsl);
        ArtifactCatalogService catalog = new ArtifactCatalogService(catalogRepo, relationRepo);
        lifecycleService = new ArtifactLifecycleService(
                catalog, artifactRepository, pinRepository);
    }

    private void insertPin(String id, String revision, String project, String tenant,
            String artifact, ContentDigest digest, Instant now) {
        dsl.transaction(c -> pinRepository.insertTx(c.dsl(), id, revision, project, tenant, artifact, digest, now));
    }

    private void seedPinnedArtifactWithReplica(String replicaId) {
        insertAvailable();
        artifactRepository.insertReplica(new com.example.platform.artifact.domain.ArtifactReplicaBinding(
                ARTIFACT_ID + ":" + replicaId, new ArtifactId(ARTIFACT_ID),
                new com.example.platform.storage.contract.StorageObjectId("s3://bucket/" + replicaId + ".mp4"),
                new com.example.platform.storage.contract.StorageReplicaId(replicaId),
                new com.example.platform.storage.contract.StorageProviderId("s3"),
                com.example.platform.artifact.domain.ReplicaRole.PRIMARY, "default", Instant.now()));
        insertPin("pin-" + replicaId, "trev-hist-1", "proj-1", TENANT,
                ARTIFACT_ID, DIGEST, Instant.now());
    }

    @Test
    void newPinBlocksDeletionUntilItsCommitIsVisible() throws Exception {
        race(true);
        assertTrue(pinRepository.isPinned(TENANT, ARTIFACT_ID));
        assertEquals(ArtifactState.AVAILABLE,
                artifactRepository.findById(TENANT, new ArtifactId(ARTIFACT_ID)).orElseThrow().state());
    }

    @Test
    void deletionWinningFirstRollsBackTheWaitingPin() throws Exception {
        race(false);
        assertFalse(pinRepository.isPinned(TENANT, ARTIFACT_ID));
        assertEquals(ArtifactState.DELETING,
                artifactRepository.findById(TENANT, new ArtifactId(ARTIFACT_ID)).orElseThrow().state());
    }

    @Test
    void mismatchedDigestCannotCreateANewHistoricalReference() {
        insertAvailable();
        assertThrows(IllegalStateException.class, () -> insertPin("stale", "trev-hist-1", "proj-1", TENANT,
                ARTIFACT_ID, ContentDigest.sha256("b".repeat(64)), Instant.now()));
        assertFalse(pinRepository.isPinned(TENANT, ARTIFACT_ID));
    }

    private void insertAvailable() {
        artifactRepository.insertRaw(new ArtifactId(ARTIFACT_ID), TENANT, "proj-1", DIGEST, 1024L,
                ArtifactMediaType.VIDEO, ArtifactKind.RENDER_MASTER, ArtifactState.AVAILABLE, null);
    }

    private boolean apply(DSLContext tx, boolean pin) {
        if (!pin) return new ArtifactRepository(tx).markDeleting(TENANT, "proj-1", ARTIFACT_ID, Instant.now());
        new ArtifactPinService(pinRepository).registerRevisionPinsTx(tx, "proj-1", "trev-hist-1", TENANT,
                java.util.List.of(new ArtifactPinService.ArtifactPin(new ArtifactId(ARTIFACT_ID), DIGEST)));
        return true;
    }

    private void race(boolean pinFirst) throws Exception {
        insertAvailable();
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var pid = new java.util.concurrent.CompletableFuture<Integer>();
            java.util.concurrent.Future<Boolean> waiting = dsl.transactionResult(first -> {
                var tx = first.dsl();
                assertTrue(apply(tx, pinFirst));
                var other = executor.submit(() -> dsl.transactionResult(second -> {
                    var contender = second.dsl();
                    contender.execute("set local lock_timeout = '12s'");
                    pid.complete(contender.fetchOne("select pg_backend_pid()").get(0, Integer.class));
                    return apply(contender, !pinFirst);
                }));
                int backend = pid.get(5, java.util.concurrent.TimeUnit.SECONDS);
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
                while (!tx.fetchOne("select pg_backend_pid() = any(pg_blocking_pids(?))", backend)
                        .get(0, Boolean.class)) {
                    assertFalse(other.isDone(), "second transaction did not wait for the first");
                    assertTrue(System.nanoTime() < deadline, "expected a database lock wait");
                    Thread.sleep(10);
                }
                return other;
            });
            if (pinFirst) {
                assertFalse(waiting.get(10, java.util.concurrent.TimeUnit.SECONDS));
            } else {
                var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> waiting.get(10, java.util.concurrent.TimeUnit.SECONDS));
                assertTrue(failure.getCause() instanceof IllegalStateException, failure::toString);
                assertTrue(failure.getCause().getMessage().contains("Revision source"));
            }
        }
    }

    @Test
    void r1_pinnedArtifactLogicalDeleteRejected() {
        seedPinnedArtifactWithReplica("rep-1");

        var check = lifecycleService.deleteCheck(TENANT, "proj-1", ARTIFACT_ID);
        assertFalse(check.deletable());
        assertTrue(check.references().stream().anyMatch(r -> "PINNED_BY_HISTORICAL_REVISION".equals(r.get("reason"))));
    }

    @Test
    void r2_pinnedLastUsableReplicaDeleteRejected() {
        seedPinnedArtifactWithReplica("rep-1");

        var check = lifecycleService.replicaDeleteCheck(TENANT, "proj-1", ARTIFACT_ID, "rep-1");
        assertFalse(check.deletable());
        assertEquals("PINNED_LAST_USABLE_REPLICA", check.reason());
    }

    @Test
    void r3_pinnedMultiReplicaPolicyConservativeReject() {
        seedPinnedArtifactWithReplica("rep-1");
        artifactRepository.insertReplica(new com.example.platform.artifact.domain.ArtifactReplicaBinding(
                ARTIFACT_ID + ":rep-2", new ArtifactId(ARTIFACT_ID),
                new com.example.platform.storage.contract.StorageObjectId("s3://bucket/rep-2.mp4"),
                new com.example.platform.storage.contract.StorageReplicaId("rep-2"),
                new com.example.platform.storage.contract.StorageProviderId("s3"),
                com.example.platform.artifact.domain.ReplicaRole.SECONDARY, "default", Instant.now()));

        // Documented bounded policy: pinned artifacts keep all replicas (no full
        // replica lifecycle tier in GCR-2) -> conservative REJECT.
        var check = lifecycleService.replicaDeleteCheck(TENANT, "proj-1", ARTIFACT_ID, "rep-1");
        assertFalse(check.deletable());
        assertEquals("PINNED_MULTI_REPLICA_CONSERVATIVE", check.reason());
    }

    @Test
    void r5_pinProtectionRequiresCanonicalArtifactPresence() {
        // DB FK (fk_artifact_pin_artifact) rejects a pin for a nonexistent Artifact —
        // canonical existence is database-enforced, not just application-validated.
        var failure = assertThrows(org.jooq.exception.DataAccessException.class, () ->
                insertPin("pin-x", "trev-hist-1", "proj-1", TENANT,
                        "art-phantom", DIGEST, Instant.now()));
        assertArtifactConstraint(failure);
        assertFalse(pinRepository.isPinned(TENANT, "art-phantom"));
        assertEquals(0, dsl.fetchCount(org.jooq.impl.DSL.table("artifacts.artifact_pin")));
    }

    @Test
    void r6_pinProtectionRejectsCrossTenantArtifactOwnership() {
        artifactRepository.insertRaw(new ArtifactId(ARTIFACT_ID), "tenant-other", DIGEST, 1024L,
                ArtifactMediaType.VIDEO, ArtifactKind.RENDER_MASTER, ArtifactState.AVAILABLE, null);

        var failure = assertThrows(org.jooq.exception.DataAccessException.class, () ->
                insertPin("pin-cross-owner", "trev-hist-1", "proj-1", TENANT,
                        ARTIFACT_ID, DIGEST, Instant.now()));

        assertArtifactConstraint(failure);
        assertFalse(pinRepository.isPinned(TENANT, ARTIFACT_ID));
        assertEquals(0, dsl.fetchCount(org.jooq.impl.DSL.table("artifacts.artifact_pin")));
    }

    private static void assertArtifactConstraint(org.jooq.exception.DataAccessException failure) {
        var postgresFailure = (org.postgresql.util.PSQLException) failure.getCause();
        assertEquals("23503", postgresFailure.getSQLState());
        assertEquals("fk_artifact_pin_artifact", postgresFailure.getServerErrorMessage().getConstraint());
    }

    @Test
    void s2_catalogProjectionDoesNotMutateCanonicalArtifact() {
        artifactRepository.insertRaw(new ArtifactId(ARTIFACT_ID), TENANT, DIGEST, 2048L,
                ArtifactMediaType.VIDEO, ArtifactKind.RENDER_MASTER, ArtifactState.AVAILABLE, null);

        // Projection read reflects canonical truth; no canonical mutation via catalog.
        var catalog = new ArtifactCatalogRepository(dsl);
        var entry = catalog.findById(TENANT, ARTIFACT_ID).orElseThrow();
        assertEquals(ARTIFACT_ID, entry.id());
        assertEquals(DIGEST.canonicalValue(), entry.checksum());

        // Canonical record unchanged after projection reads.
        var canonical = artifactRepository.findById(TENANT, new ArtifactId(ARTIFACT_ID)).orElseThrow();
        assertEquals(2048L, canonical.byteLength());
        assertEquals(DIGEST, canonical.contentDigest());
    }

    @Test
    void r7_replicaDeleteCheckIsBoundToTheAddressedProject() {
        seedPinnedArtifactWithReplica("rep-1");

        // The addressed Artifact belongs to proj-1; addressing it under another project
        // fails closed (AUTH-ARTIFACT-BOUNDARY-FIX-002).
        assertThrows(PlatformException.class,
                () -> lifecycleService.replicaDeleteCheck(TENANT, "proj-other", ARTIFACT_ID, "rep-1"));
    }
}
