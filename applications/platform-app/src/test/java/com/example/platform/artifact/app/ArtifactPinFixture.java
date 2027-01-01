package com.example.platform.artifact.app;

import com.example.platform.artifact.domain.ArtifactQueryService;
import com.example.platform.artifact.infrastructure.ArtifactPinRepository;
import com.example.platform.artifact.infrastructure.ArtifactRepository;
import com.example.platform.artifact.infrastructure.JooqArtifactQueryService;
import org.jooq.DSLContext;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Build both pin collaborators against the same transaction-bound context. */
public final class ArtifactPinFixture {
    private ArtifactPinFixture() {}

    public static ArtifactApplicationQuery application(DSLContext db) {
        return new com.example.platform.artifact.infrastructure.JooqArtifactApplicationQuery(db);
    }

    public static ArtifactLifecycleService lifecycle(DSLContext db) {
        var catalog = new ArtifactCatalogService(new ArtifactCatalogRepository(db), new ArtifactRelationRepository(db));
        return new ArtifactLifecycleService(catalog, new ArtifactRepository(db), new ArtifactPinRepository(db));
    }

    public static boolean markDeleting(DSLContext db, ArtifactOutputReference output) {
        var scope = output.scope();
        return new ArtifactRepository(db).markDeleting(scope.tenantId(), scope.projectId(),
                output.artifactId().value(), java.time.Instant.now());
    }

    public static void assertDeliveryProtectsReplica(DSLContext db, ArtifactOutputReference output,
                                                     String wrongTenant, String wrongProject, String replica) {
        var repo = new ArtifactRepository(db);
        String tenant = output.scope().tenantId();
        String project = output.scope().projectId();
        String id = output.artifactId().value();
        assertFalse(repo.hasDeliveryReference(wrongTenant, project, id));
        assertFalse(repo.hasDeliveryReference(tenant, wrongProject, id));
        assertFalse(markDeleting(db, output));
        assertFalse(repo.deleteReplica(tenant, id, replica));
        assertEquals(1, repo.countReplicas(tenant, id));
    }

    public static ArtifactQueryService query(DSLContext dsl) {
        return new JooqArtifactQueryService(new ArtifactRepository(dsl), new ArtifactRelationRepository(dsl));
    }

    public static ArtifactPinService pins(DSLContext dsl) {
        return new ArtifactPinService(new ArtifactPinRepository(dsl));
    }
}
