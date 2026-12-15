package com.example.platform.artifact.app;

import com.example.platform.artifact.domain.ArtifactQueryService;
import com.example.platform.artifact.infrastructure.ArtifactPinRepository;
import com.example.platform.artifact.infrastructure.ArtifactRepository;
import com.example.platform.artifact.infrastructure.JooqArtifactQueryService;
import org.jooq.DSLContext;

/** Build both pin collaborators against the same transaction-bound context. */
public final class ArtifactPinFixture {
    private ArtifactPinFixture() {}

    public static ArtifactApplicationQuery application(DSLContext db) {
        return new com.example.platform.artifact.infrastructure.JooqArtifactApplicationQuery(db);
    }

    public static ArtifactQueryService query(DSLContext dsl) {
        return new JooqArtifactQueryService(new ArtifactRepository(dsl), new ArtifactRelationRepository(dsl));
    }

    public static ArtifactPinService pins(DSLContext dsl) {
        return new ArtifactPinService(new ArtifactPinRepository(dsl));
    }
}
