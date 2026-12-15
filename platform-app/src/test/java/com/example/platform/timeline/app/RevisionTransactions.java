package com.example.platform.timeline.app;

import com.example.platform.artifact.app.ArtifactPinFixture;
import com.example.platform.timeline.adapter.JdbcEffectDefinitionVersionRegistry;
import com.example.platform.timeline.adapter.JdbcEffectSemanticSnapshotStore;
import com.example.platform.timeline.adapter.JdbcTimelineRevisionSemanticContextStore;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.app.DefaultTimelineRevisionPersistence;
import com.example.platform.timeline.app.TimelineArtifactPinValidator;
import com.example.platform.timeline.app.TimelineDocumentJsonSerializer;
import com.example.platform.timeline.app.TimelineMergeEngine;
import com.example.platform.timeline.app.TimelinePatchApplicationService;
import com.example.platform.timeline.app.TimelineRevisionDiffQuery;
import com.example.platform.timeline.app.TimelineRevisionDiffService;
import com.example.platform.timeline.app.TimelineRevisionRefHeadUpdateAdapter;
import com.example.platform.timeline.app.TimelineRevisionRefMutation;
import com.example.platform.timeline.app.TimelineRevisionSaveService;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.diff.application.TimelinePatchApplier;
import com.example.platform.timeline.diff.merge.TimelineMergeConflictDetector;
import com.example.platform.timeline.diff.merge.plan.TimelineNonConflictingMergePlanner;
import com.example.platform.timeline.diff.merge.preview.TimelineMergePreviewService;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority;
import org.jooq.DSLContext;

/** Real timeline assembly and scoped persistence observations for the migration matrix. */
public final class RevisionTransactions {
    private final DSLContext dsl;
    private final com.example.platform.outbox.app.OutboxEventService outbox;
    public final TimelineContentDigester digester;
    public final TimelineRevisionRefMutation revisionRefMutation;
    private final TimelineSnapshotService snapshotService;
    private final TimelineRevisionRepository revisionRepository;
    public final TimelineRevisionSaveService saveService;
    public final TimelinePatchApplicationService patchService;
    public final TimelineRevisionDiffQuery diffQuery;
    public final TimelineMergeEngine mergeEngine;

    public RevisionTransactions(DSLContext dsl, com.example.platform.outbox.app.OutboxEventService outbox) {
        this.dsl = dsl;
        this.outbox = outbox;
        digester = new TimelineContentDigester();
        revisionRefMutation = new TimelineRevisionRefMutation(dsl);
        snapshotService = new TimelineSnapshotService(dsl);
        revisionRepository = new TimelineRevisionRepository(dsl);
        saveService = newSaveService(
                request -> com.example.platform.shared.authorization.AuthorizationDecision.allow("test"));
        patchService = new TimelinePatchApplicationService(
                saveService, revisionRefMutation, digester);
        diffQuery = new TimelineRevisionDiffQuery(
                revisionRepository, snapshotService, new TimelineRevisionDiffService());
        var preview = new TimelineMergePreviewService(new TimelineMergeConflictDetector());
        mergeEngine = new TimelineMergeEngine(
                revisionRepository,
                snapshotService,
                saveService,
                preview,
                new TimelineNonConflictingMergePlanner(preview),
                new TimelinePatchApplier(),
                TimelineDocumentJsonSerializer.mapper(),
                new TimelineArtifactPinValidator(ArtifactPinFixture.query(dsl)),
                ArtifactPinFixture.pins(dsl),
                dsl);
    }

    public TimelineRevisionSaveService newSaveService(
            com.example.platform.identity.api.authorization.AuthorizationDecisionPort authorization) {
        var artifactQuery = ArtifactPinFixture.query(dsl);
        return new TimelineRevisionSaveService(
                dsl,
                revisionRefMutation,
                digester,
                snapshotService,
                new TimelineArtifactPinValidator(artifactQuery),
                ArtifactPinFixture.pins(dsl),
                new EffectSemanticSnapshotAuthority(
                        new JdbcEffectDefinitionVersionRegistry(dsl),
                        new JdbcEffectSemanticSnapshotStore(dsl)),
                new JdbcTimelineRevisionSemanticContextStore(dsl),
                new DefaultTimelineRevisionPersistence(),
                new TimelineRevisionRefHeadUpdateAdapter(revisionRefMutation),
                authorization, outbox);
    }

    public record Saved(String payloadJson, String contentHash, String authorUserId) {}

    public Saved persisted(String revision, String project, String tenant) {
        var row = revisionRepository.findOwnedById(revision, project, tenant).orElseThrow();
        var snapshot = snapshotService.findOwnedById(project, tenant, row.snapshotId()).orElseThrow();
        return new Saved(snapshot.payloadJson(), row.contentHash(), row.authorUserId());
    }
}
