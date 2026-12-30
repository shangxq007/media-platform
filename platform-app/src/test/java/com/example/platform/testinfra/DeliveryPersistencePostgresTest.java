package com.example.platform.testinfra;

import com.example.platform.delivery.app.DeliveryPersistenceAssertions;
import com.example.platform.artifact.app.ArtifactOutputReference;
import com.example.platform.artifact.app.ArtifactPinFixture;
import com.example.platform.artifact.app.ArtifactScope;
import com.example.platform.artifact.infrastructure.ArtifactRepository;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.test.TestDatabaseConnectionProvider;
import com.example.platform.shared.web.PlatformException;
import java.time.Instant;
import org.jooq.SQLDialect;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeliveryPersistencePostgresTest {
    private static final String TENANT = "tenant-a", PROJECT = "project-a", ID = "artifact-a";
    private static final ArtifactOutputReference OUTPUT = new ArtifactOutputReference(
            new ArtifactScope(TENANT, PROJECT, "job-a"), new ArtifactId(ID));

    @Test void committedDeliveryProtectsBothLogicalStateAndReplica() throws Exception {
        try (var w = new GraphRenderLifecycleIT.World()) {
            w.artifact(ID, TENANT, PROJECT, "job-a", "RENDER_MASTER");
            w.db.execute("""
                    insert into artifacts.artifact_replica(artifact_id,replica_id,provider_id,storage_object_id,created_at)
                    values (?, 'replica', 'local', 'fixture', current_timestamp)
                    """, ID);
            var lifecycle = ArtifactPinFixture.lifecycle(w.db);
            assertTrue(lifecycle.deleteCheck(TENANT, PROJECT, ID).deletable());
            DeliveryPersistenceAssertions.accept(w.db);
            var check = lifecycle.deleteCheck(TENANT, PROJECT, ID);
            assertFalse(check.deletable());
            assertEquals("REFERENCED_BY_DELIVERY", check.references().getFirst().get("reason"));
            assertFalse(lifecycle.replicaDeleteCheck(TENANT, PROJECT, ID, "replica").deletable());
            assertThrows(PlatformException.class, () -> lifecycle.tombstone(TENANT, PROJECT, ID));
            var repo = new ArtifactRepository(w.db);
            assertFalse(repo.hasDeliveryReference("tenant-b", PROJECT, ID));
            assertFalse(repo.hasDeliveryReference(TENANT, "project-b", ID));
            assertFalse(repo.markDeleting(TENANT, PROJECT, ID, Instant.now()));
            assertFalse(repo.deleteReplica(TENANT, ID, "replica"));
            assertEquals(1, repo.countReplicas(TENANT, ID));
            assertEquals(1, w.count("publication.delivery"));
            assertEquals("AVAILABLE", w.db.fetchValue("select state from artifacts.artifact where id=?", ID));
        }
    }

    @Test void referenceHeldUntilCommitExcludesAConcurrentTombstone() throws Exception {
        try (var w = new GraphRenderLifecycleIT.World();
             var other = TestDatabaseConnectionProvider.fromControlledLaunch().openConnection()) {
            w.artifact(ID, TENANT, PROJECT, "job-a", "RENDER_MASTER");
            var query = ArtifactPinFixture.application(w.db);
            var second = DSL.using(other, SQLDialect.POSTGRES);
            second.execute("set lock_timeout = '500ms'");
            var repo = new ArtifactRepository(second);
            assertThrows(IllegalStateException.class, () -> query.lockAvailableOutput(OUTPUT));
            w.tx(() -> {
                assertTrue(query.lockAvailableOutput(OUTPUT));
                var locked = assertThrows(DataAccessException.class,
                        () -> repo.markDeleting(TENANT, PROJECT, ID, Instant.now()));
                assertEquals("55P03", locked.sqlState());
                DeliveryPersistenceAssertions.accept(w.db);
                return null;
            });
            assertFalse(repo.markDeleting(TENANT, PROJECT, ID, Instant.now()));
            other.setTransactionIsolation(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
            assertThrows(IllegalStateException.class, () -> repo.markDeleting(TENANT, PROJECT, ID, Instant.now()));
            assertEquals(1, w.count("publication.delivery"));
        }
    }

    @Test void tombstoneWinsAfterRollbackAndPreventsAStaleSelection() throws Exception {
        try (var w = new GraphRenderLifecycleIT.World()) {
            w.artifact(ID, TENANT, PROJECT, "job-a", "RENDER_MASTER");
            var query = ArtifactPinFixture.application(w.db);
            var foreign = new ArtifactOutputReference(
                    new ArtifactScope("tenant-b", "project-b", "job-b"), OUTPUT.artifactId());
            var interrupted = assertThrows(IllegalStateException.class, () -> w.tx(() -> {
                assertFalse(query.lockAvailableOutput(foreign));
                assertTrue(query.lockAvailableOutput(OUTPUT));
                DeliveryPersistenceAssertions.accept(w.db);
                throw new IllegalStateException("rollback before publication");
            }));
            assertEquals("rollback before publication", interrupted.getMessage());
            assertTrue(new ArtifactRepository(w.db).markDeleting(TENANT, PROJECT, ID, Instant.now()));
            assertFalse(w.tx(() -> query.lockAvailableOutput(OUTPUT)));
            assertEquals(0, w.count("publication.delivery"));
        }
    }

    @Test void uniqueRequestIsScopedAndAcceptedIdentityCannotBeChangedOrDeleted() throws Exception {
        try(var w=new GraphRenderLifecycleIT.World()) {
            w.artifact("artifact-a","tenant-a","project-a","job-a","RENDER_MASTER");
            DeliveryPersistenceAssertions.uniqueAndImmutable(w.db);
        }
    }
    @Test void crossScopeArtifactAndJobReferencesAreRejectedAndFailedTransactionRollsBack() throws Exception {
        try(var w=new GraphRenderLifecycleIT.World()) {
            w.artifact("artifact-a","tenant-a","project-a","job-a","RENDER_MASTER");
            DeliveryPersistenceAssertions.crossScopeAndRollback(w.db, w::tx);
            assertEquals(0,w.count("publication.delivery"));
        }
    }
}
