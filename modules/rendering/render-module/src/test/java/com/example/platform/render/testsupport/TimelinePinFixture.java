package com.example.platform.render.testsupport;

import com.example.platform.artifact.app.ArtifactPinService;
import com.example.platform.artifact.app.ArtifactRelationRepository;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.artifact.infrastructure.ArtifactPinRepository;
import com.example.platform.artifact.infrastructure.ArtifactRepository;
import com.example.platform.artifact.infrastructure.JooqArtifactQueryService;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.app.TimelineArtifactPinValidator;
import org.jooq.DSLContext;

/** Real pin validation and persistence for a controlled, project-owned test source. */
public final class TimelinePinFixture {
    public static final String ARTIFACT = "artifact-S-v1";
    public static final String STREAM = "stream-S-video";
    public static final String DIGEST = "0123456789abcdef".repeat(4);

    private TimelinePinFixture() {}

    public static void insertSource(DSLContext dsl, String tenantId, String projectId) {
        new ArtifactRepository(dsl).insertRaw(new ArtifactId(ARTIFACT), tenantId, projectId,
                ContentDigest.sha256(DIGEST), 1024L, ArtifactMediaType.VIDEO,
                ArtifactKind.SOURCE_MEDIA, ArtifactState.AVAILABLE, null);
    }

    public static TimelineArtifactPinValidator validator(DSLContext dsl) {
        return new TimelineArtifactPinValidator(new JooqArtifactQueryService(
                new ArtifactRepository(dsl), new ArtifactRelationRepository(dsl)));
    }

    public static ArtifactPinService pins(DSLContext dsl) {
        return new ArtifactPinService(new ArtifactPinRepository(dsl));
    }
}
