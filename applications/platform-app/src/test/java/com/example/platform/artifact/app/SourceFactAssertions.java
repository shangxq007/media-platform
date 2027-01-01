package com.example.platform.artifact.app;

import java.util.List;
import org.jooq.DSLContext;
import static org.junit.jupiter.api.Assertions.*;

public final class SourceFactAssertions {
    private SourceFactAssertions() {}
    public static void verify(DSLContext db, String hash) {
        var store = new com.example.platform.artifact.infrastructure.ArtifactSourceFactsStore(db, org.mockito.Mockito.mock(
                com.example.platform.artifact.app.ArtifactContentRead.class),
                new org.springframework.beans.factory.support.DefaultListableBeanFactory().getBeanProvider(
                        com.example.platform.artifact.contract.ArtifactSourceProbePort.class));
        var scope = new com.example.platform.artifact.contract.ArtifactScope("tenant-a", "workspace-a", "project-a");
        var id = new com.example.platform.shared.identity.ArtifactId("source-facts");
        var digest = com.example.platform.shared.digest.ContentDigest.sha256(hash);
        var duration = com.example.platform.shared.time.MediaTime.ofTicks(1, 1);
        var facts = new com.example.platform.artifact.contract.ArtifactSourceFacts(duration,
                List.of(new com.example.platform.artifact.contract.ArtifactSourceFacts.Stream("source-facts:s0",
                        com.example.platform.artifact.contract.ArtifactSourceFacts.Kind.VIDEO, duration)));
        store.record(scope, id, digest, facts);
        store.record(scope, id, digest, facts);
        var newlyObservableDisplay = new com.example.platform.artifact.contract.ArtifactSourceFacts(duration,
                List.of(new com.example.platform.artifact.contract.ArtifactSourceFacts.Stream("source-facts:s0",
                        com.example.platform.artifact.contract.ArtifactSourceFacts.Kind.VIDEO, duration, "9:32")));
        store.record(scope, id, digest, newlyObservableDisplay);
        assertEquals(facts, store.find("tenant-a", "project-a", id, digest).orElseThrow());
        assertTrue(store.find("tenant-a", "other-project", id, digest).isEmpty());
        assertThrows(RuntimeException.class, () -> db.execute("update artifacts.artifact set audit_provenance='{}'::jsonb where id='source-facts'"));
        assertEquals(facts, store.find("tenant-a", "project-a", id, digest).orElseThrow());
    }
}
