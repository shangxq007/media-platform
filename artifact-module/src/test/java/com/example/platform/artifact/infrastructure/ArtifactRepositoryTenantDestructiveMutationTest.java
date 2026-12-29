package com.example.platform.artifact.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ArtifactReplicaBinding;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.artifact.domain.ReplicaRole;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.artifact.testutil.ArtifactSchemaFixture;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.storage.contract.StorageObjectId;
import com.example.platform.storage.contract.StorageProviderId;
import com.example.platform.storage.contract.StorageReplicaId;
import java.time.Instant;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ArtifactRepositoryTenantDestructiveMutationTest extends PostgresTestContainerSupport {

    private static final String OWNER = "tenant-owner";
    private static final String OTHER = "tenant-other";
    private static final String PROJECT = "prj-owner";
    private static DataSource dataSource;
    private static DSLContext dsl;

    private ArtifactRepository repository;

    @BeforeAll
    static void createDataSourceFixture() {
        dataSource = createDataSource();
        dsl = ArtifactSchemaFixture.migrated(dataSource);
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
        repository = new ArtifactRepository(dsl);
    }

    @Test
    void crossTenantUpdateStateAndMarkPurgedAreRejectedWithoutMutation() {
        ArtifactId updateId = insertArtifact("art-update", ArtifactState.AVAILABLE);
        ArtifactId purgeId = insertArtifact("art-purge", ArtifactState.DELETING);

        assertFalse(repository.markDeleting(
                OTHER, PROJECT, updateId.value(), Instant.now()));
        assertFalse(repository.markPurged(OTHER, PROJECT, purgeId.value(), Instant.now()));
        // Cross-PROJECT is also rejected: the addressed Artifact must be in the
        // authorized project (AUTH-ARTIFACT-BOUNDARY-FIX-002).
        assertFalse(repository.markDeleting(
                OWNER, "prj-other", updateId.value(), Instant.now()));

        assertEquals(ArtifactState.AVAILABLE,
                repository.findById(OWNER, updateId).orElseThrow().state());
        assertEquals(ArtifactState.DELETING,
                repository.findById(OWNER, purgeId).orElseThrow().state());
    }

    @Test
    void crossTenantDeleteReplicaCannotDeleteOwnersReplica() {
        ArtifactId artifactId = insertArtifact("art-replica", ArtifactState.AVAILABLE);
        insertReplica(artifactId, "rep-1");

        assertFalse(repository.deleteReplica(OTHER, artifactId.value(), "rep-1"));
        assertEquals(1L, repository.countReplicas(OWNER, artifactId.value()));
    }

    @Test
    void sameTenantLifecycleMutationsSucceed() {
        ArtifactId updateId = insertArtifact("art-update", ArtifactState.AVAILABLE);
        ArtifactId purgeId = insertArtifact("art-purge", ArtifactState.DELETING);
        ArtifactId replicaId = insertArtifact("art-replica", ArtifactState.AVAILABLE);
        insertReplica(replicaId, "rep-1");

        assertTrue(repository.markDeleting(
                OWNER, PROJECT, updateId.value(), Instant.now()));
        assertFalse(repository.markPurged(OWNER, "foreign", purgeId.value(), Instant.now()));
        assertFalse(repository.markPurged(OWNER, PROJECT, purgeId.value(), Instant.EPOCH));
        assertFalse(repository.markPurged(OWNER, PROJECT, replicaId.value(), Instant.now()));
        assertTrue(repository.markPurged(OWNER, PROJECT, purgeId.value(), Instant.now()));
        assertFalse(repository.markPurged(OWNER, PROJECT, purgeId.value(), Instant.now()));
        assertFalse(repository.markDeleting(OWNER, PROJECT, purgeId.value(), Instant.now()));
        assertTrue(repository.deleteReplica(OWNER, replicaId.value(), "rep-1"));

        assertEquals(ArtifactState.DELETING,
                repository.findById(OWNER, updateId).orElseThrow().state());
        assertEquals(ArtifactState.DELETED,
                repository.findById(OWNER, purgeId).orElseThrow().state());
        assertEquals(0L, repository.countReplicas(OWNER, replicaId.value()));
    }

    @Test
    void destructiveOperationsRejectNullBlankAndWildcardTenant() {
        assertThrows(IllegalArgumentException.class,
                () -> repository.findTombstonedBefore(null, "prj-1", Instant.now()));
        assertThrows(IllegalArgumentException.class,
                () -> repository.findTombstonedBefore(OWNER, " ", Instant.now()));
        assertThrows(IllegalArgumentException.class,
                () -> repository.markDeleting(" ", PROJECT, "art-1", Instant.now()));
        assertThrows(IllegalArgumentException.class,
                () -> repository.markDeleting(OWNER, " ", "art-1", Instant.now()));
        assertThrows(IllegalArgumentException.class,
                () -> repository.markPurged("*", PROJECT, "art-1", Instant.now()));
        assertThrows(IllegalArgumentException.class,
                () -> repository.deleteReplica(null, "art-1", "rep-1"));
    }

    private ArtifactId insertArtifact(String value, ArtifactState state) {
        ArtifactId artifactId = new ArtifactId(value);
        repository.insertRaw(artifactId, OWNER, PROJECT, ContentDigest.sha256("a".repeat(64)), 10L,
                ArtifactMediaType.VIDEO, ArtifactKind.RENDER_MASTER, state,
                state == ArtifactState.DELETING ? Instant.now().minusSeconds(864_000) : null);
        return artifactId;
    }

    private void insertReplica(ArtifactId artifactId, String replicaId) {
        repository.insertReplica(new ArtifactReplicaBinding(
                artifactId.value() + ":" + replicaId,
                artifactId,
                new StorageObjectId("opaque-" + artifactId.value()),
                new StorageReplicaId(replicaId),
                new StorageProviderId("provider-a"),
                ReplicaRole.PRIMARY,
                "default",
                Instant.now()));
    }
}
