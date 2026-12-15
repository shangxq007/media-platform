package com.example.platform.testinfra;

import com.example.platform.delivery.app.DeliveryPersistenceAssertions;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeliveryPersistencePostgresTest {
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
