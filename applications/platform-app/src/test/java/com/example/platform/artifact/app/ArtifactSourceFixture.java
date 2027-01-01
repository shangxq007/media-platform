package com.example.platform.artifact.app;

import com.example.platform.artifact.contract.ArtifactScope;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.contract.ArtifactSourceProbePort;
import com.example.platform.artifact.contract.ArtifactUploadAdmissionPort;
import com.example.platform.artifact.domain.ArtifactCommitService;
import com.example.platform.artifact.infrastructure.ArtifactSourceFactsStore;
import com.example.platform.artifact.infrastructure.ArtifactUploadAdmissionService;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.storage.api.StoragePlacementQuery;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** Only the rollback case substitutes a store. Seed and replay use the actual transaction-bound bean. */
public final class ArtifactSourceFixture {
    private final ArtifactSourceFactsStore observations = mock(ArtifactSourceFactsStore.class);

    public ArtifactUploadAdmissionPort admission(StoragePlacementQuery storage, ArtifactCommitService commits,
            ObjectProvider<ArtifactSourceProbePort> probe, PlatformTransactionManager transactions) {
        return new ArtifactUploadAdmissionService(storage, commits, probe, observations, transactions);
    }

    public static boolean isContentController(Class<?> handler) {
        return handler == com.example.platform.artifact.api.SourceArtifactContentController.class;
    }

    public void assertNoObservations() {
        verifyNoInteractions(observations);
    }

    public static void record(BeanFactory context, ArtifactScope scope, ArtifactId id,
                              ContentDigest digest, ArtifactSourceFacts facts) {
        context.getBean(ArtifactSourceFactsStore.class).record(scope, id, digest, facts);
    }
}
