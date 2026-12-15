package com.example.platform.artifact;

import com.example.platform.artifact.app.ArtifactApplicationQuery;
import com.example.platform.artifact.app.ArtifactRelationRepository;
import com.example.platform.artifact.app.ArtifactContentRead;
import com.example.platform.artifact.domain.ArtifactCommitService;
import com.example.platform.artifact.infrastructure.ArtifactContentReadService;
import com.example.platform.artifact.infrastructure.ArtifactRepository;
import com.example.platform.artifact.infrastructure.JooqArtifactApplicationQuery;
import com.example.platform.artifact.infrastructure.JooqArtifactCommitService;
import com.example.platform.artifact.infrastructure.JooqArtifactQueryService;
import com.example.platform.storage.api.StoragePlacementQuery;
import com.example.platform.storage.api.VerifiedStorageRead;
import org.jooq.DSLContext;
import org.springframework.context.annotation.Bean;

/** Explicitly imported by the source read integration test. */
public class LocalArtifactBeans {
    @Bean ArtifactRepository artifactRepository(DSLContext dsl) { return new ArtifactRepository(dsl); }
    @Bean ArtifactRelationRepository relationRepository(DSLContext dsl) {
        return new ArtifactRelationRepository(dsl);
    }
    @Bean ArtifactCommitService commits(ArtifactRepository artifacts,
            ArtifactRelationRepository relations, DSLContext dsl) {
        return new JooqArtifactCommitService(artifacts, relations, dsl);
    }
    @Bean ArtifactApplicationQuery scopedArtifacts(DSLContext dsl) {
        return new JooqArtifactApplicationQuery(dsl);
    }
    @Bean com.example.platform.artifact.domain.ArtifactQueryService artifacts(
            ArtifactRepository repository, ArtifactRelationRepository relations) {
        return new JooqArtifactQueryService(repository, relations);
    }
    @Bean ArtifactContentRead artifactContentRead(ArtifactApplicationQuery scopedArtifacts,
            com.example.platform.artifact.domain.ArtifactQueryService artifacts,
            VerifiedStorageRead verifiedStorageRead, StoragePlacementQuery placements) {
        return new ArtifactContentReadService(scopedArtifacts, artifacts, verifiedStorageRead,
                placements);
    }
}
