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

    /** Insert a separate witnessed predecessor shape, never rewrite the current fixture revision. */
    public static String predecessor(DSLContext dsl, String tenant, String project,
            com.example.platform.timeline.version.TimelineRevision source, int number,
            String revisionVersion, String snapshotVersion, boolean bound) {
        String revision = "prior-" + number;
        String snapshot = "prior-snapshot-" + number;
        String payload = dsl.fetchOne("""
                select s.payload_json from timeline.timeline_revision r
                  join timeline.timeline_snapshot s on r.snapshot_id=s.id
                   and r.project_id=s.project_id and r.tenant_id=s.tenant_id
                 where r.tenant_id=? and r.project_id=? and r.id=?
                """, tenant, project, source.revisionId()).get(0, String.class)
                .replace("timeline-2.0", "timeline-1.0");
        if (bound) {
            payload = payload.replace("\"mediaStreamId\":",
                    "\"mediaAssetId\":\"batch-VIDEO\",\"mediaStreamId\":");
            if (!payload.contains("\"mediaAssetId\"")) throw new AssertionError("historical pin fixture missing");
        }
        String digest = "timeline-1.0".equals(snapshotVersion)
                ? new TimelineContentDigester().predecessorDigest(payload)
                : source.semanticContext().timelineContentDigest();
        var effect = source.semanticContext().effectReference();
        var commitment = com.example.platform.timeline.semantics.effect.TimelineRevisionEffectSemanticCommitment
                .revisionEffectSemanticDigest(digest, effect);
        var historical = new com.example.platform.timeline.version.TimelineRevisionSemanticContext(
                digest, effect, commitment, source.semanticContext().digestContractVersion());
        dsl.execute("""
                insert into timeline.timeline_snapshot(id, tenant_id, project_id, payload_json, schema_version)
                values (?, ?, ?, ?, ?)
                """, snapshot, tenant, project, payload, snapshotVersion);
        dsl.execute("""
                insert into timeline.timeline_revision(id, tenant_id, project_id, revision_number,
                    snapshot_id, content_hash, schema_version, source, author_user_id, created_at)
                values (?, ?, ?, ?, ?, ?, ?, 'edit', ?, now())
                """, revision, tenant, project, number, snapshot, digest, revisionVersion, source.createdBy());
        new JdbcTimelineRevisionSemanticContextStore(dsl).storeTx(dsl, project, tenant, revision, historical);
        return revision;
    }

    public static void lockLabels(DSLContext dsl, String tenant, String project, String revision) {
        ShotLabelVersions.lockScope(dsl, new ShotLabelVersions.Scope(tenant, project, revision));
    }
}
