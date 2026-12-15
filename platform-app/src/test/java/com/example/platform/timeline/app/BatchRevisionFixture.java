package com.example.platform.timeline.app;

import com.example.platform.artifact.app.ArtifactPinFixture;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.outbox.app.OutboxEventService;
import com.example.platform.timeline.adapter.JdbcEffectDefinitionVersionRegistry;
import com.example.platform.timeline.adapter.JdbcEffectSemanticSnapshotStore;
import com.example.platform.timeline.adapter.JdbcTimelineRevisionSemanticContextStore;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels;
import com.example.platform.timeline.app.shotlabels.TimelineShotLabelService;
import com.example.platform.timeline.infrastructure.shotlabels.ShotLabelVersions;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority;
import org.jooq.DSLContext;

/** Real JDBC revision, label and effect stores for operation transaction tests. */
public record BatchRevisionFixture(TimelineRevisionSaveService saves, TimelineRevisionQueryService queries,
                                   TimelineShotLabels labels) {
    public static BatchRevisionFixture connect(DSLContext dsl, TimelineContentDigester digester,
            AuthorizationDecisionPort authorization, OutboxEventService outbox) {
        var refMutation = new TimelineRevisionRefMutation(dsl);
        var snapshotService = new TimelineSnapshotService(dsl);
        var artifactQuery = ArtifactPinFixture.query(dsl);
        var saveService = new TimelineRevisionSaveService(
                dsl,
                refMutation,
                digester,
                snapshotService,
                new TimelineArtifactPinValidator(artifactQuery),
                ArtifactPinFixture.pins(dsl),
                new EffectSemanticSnapshotAuthority(
                        new JdbcEffectDefinitionVersionRegistry(dsl),
                        new JdbcEffectSemanticSnapshotStore(dsl)),
                new JdbcTimelineRevisionSemanticContextStore(dsl),
                new DefaultTimelineRevisionPersistence(),
                new TimelineRevisionRefHeadUpdateAdapter(refMutation),
                authorization,
                outbox);
        var revisionQueries = new TimelineRevisionQueryService(new TimelineRevisionRepository(dsl), snapshotService,
                new TimelineRevisionDiffService());
        var labels = new TimelineShotLabelService(revisionQueries, new ShotLabelVersions(dsl));
        return new BatchRevisionFixture(saveService, revisionQueries, labels);
    }

    public static com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotStore snapshots(DSLContext dsl) {
        return new JdbcEffectSemanticSnapshotStore(dsl);
    }

    public static void lockLabels(DSLContext dsl, String tenant, String project, String revision) {
        ShotLabelVersions.lockScope(dsl, new ShotLabelVersions.Scope(tenant, project, revision));
    }
}
