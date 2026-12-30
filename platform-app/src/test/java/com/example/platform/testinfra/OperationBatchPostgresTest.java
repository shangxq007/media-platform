package com.example.platform.testinfra;

import com.example.platform.timeline.app.BatchRevisionFixture;
import com.example.platform.audio.domain.mix.AudioGain;
import com.example.platform.audio.domain.mix.AudioMasterBus;
import com.example.platform.audio.domain.mix.AudioMix;
import com.example.platform.audio.domain.mix.AudioMixInput;
import com.example.platform.audio.domain.mix.AudioRoute;
import com.example.platform.identity.api.authorization.AuthorizationDecisionPort;
import com.example.platform.operation.batch.BatchCommitResult;
import com.example.platform.operation.batch.BatchErrorCode;
import com.example.platform.operation.batch.BatchException;
import com.example.platform.operation.batch.OperationBatchContext;
import com.example.platform.operation.batch.OperationBatchRequest;
import com.example.platform.operation.batch.ProposalBasis;
import com.example.platform.operation.application.BatchCommitProvenance;
import com.example.platform.operation.batch.VersionedAggregateRef;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.operation.operation.OperationParameters;
import com.example.platform.operation.operation.OperationRequest;
import com.example.platform.operation.operation.OperationTargetRequest;
import com.example.platform.operation.application.CanonicalBatchInvocationService;
import com.example.platform.operation.application.OperationPlanApplyService;
import com.example.platform.operation.operation.OperationRequestResolver;
import com.example.platform.operation.plan.ApplyContext;
import com.example.platform.operation.plan.OperationPlanner;
import com.example.platform.operation.plan.TargetRevisionRef;
import com.example.platform.operation.application.SubtitleFontPolicy;
import com.example.platform.operation.application.TimelineBatchTargetDomain;
import com.example.platform.operation.application.TimelineBatchCommand;
import com.example.platform.operation.application.TimelineBatchCommandMapper;
import com.example.platform.operation.application.TimelineOperationStep;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.outbox.app.OutboxEventRouter;
import com.example.platform.outbox.app.OutboxEventService;
import com.example.platform.outbox.app.PostgresNotificationService;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.shared.authorization.AuthorizationRequest;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.composition.TimelineSourceValidation;
import com.example.platform.timeline.api.revision.TimelineMutationContext;
import com.example.platform.timeline.api.event.TimelineOutboxEvents;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels;
import com.example.platform.timeline.api.shotlabels.EditorialVocabulary;
import com.example.platform.timeline.api.event.TimelineRestoredEvent;
import com.example.platform.timeline.app.InternalTimelineValidationService;
import com.example.platform.timeline.app.TimelineRevisionSaveService;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineClipId;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonicalmodel.CanonicalTransition;
import com.example.platform.timeline.canonicalmodel.VerticalPushDirection;
import com.example.platform.timeline.canonicalmodel.WipeCurve;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.example.platform.timeline.semantics.effect.ClipEffectTarget;
import com.example.platform.timeline.semantics.effect.PictureAnimation;
import com.example.platform.timeline.semantics.effect.PictureChannel;
import com.example.platform.timeline.semantics.effect.PositionKeys;
import com.example.platform.timeline.semantics.effect.IntervalEasing;
import com.example.platform.timeline.semantics.effect.EffectInstance;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotCanonicalSemantics;
import com.example.platform.timeline.semantics.relationship.GroupId;
import com.example.platform.timeline.semantics.relationship.GroupRelationship;
import com.example.platform.timeline.semantics.relationship.SyncRelationship;
import com.example.platform.timeline.semantics.selection.SelectionSpec;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import com.example.platform.timeline.version.TimelineRevision;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.conf.MappedSchema;
import org.jooq.conf.RenderMapping;
import org.jooq.conf.Settings;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL 18 integration matrix for ordered Operation batches.
 *
 * <p>Uses the production Timeline revision authority and the production batch
 * domain adapter. Source validation and authorization are stubbed only where the
 * test target has no real artifact/identity authority; the add-with-real-artifact
 * chain is covered by the product E2E.
 */
class OperationBatchPostgresTest extends PostgresTestContainerSupport {

    private static final String TENANT = "ta";
    private static final String PROJECT = "p-batch";
    private static final String ACTOR = "author-1";
    private static final String SCHEMA = isolatedSchemaName();

    private static JdbcTemplate jdbc;
    private static DataSource dataSource;
    private static DSLContext dsl;
    private static Flyway flyway;

    private TimelineRevisionSaveService saveService;
    private OutboxEventService outbox;
    private OutboxEventRouter eventRouter;
    private StubAuthorization authorization;
    private CanonicalBatchInvocationService batch;
    private TimelineBatchTargetDomain domain;
    private TimelineContentDigester digester;
    private TimelineShotLabels labels;

    @BeforeAll
    static void migrateExactCanonicalV1() {
        String scopedUrl = scopedJdbcUrl(SCHEMA);
        flyway = Flyway.configure()
                .dataSource(scopedUrl, username(), password())
                .schemas("public")
                .defaultSchema("public")
                .createSchemas(true)
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();
        var source = new DriverManagerDataSource();
        source.setDriverClassName(driverClassName());
        source.setUrl(scopedUrl);
        source.setUsername(username());
        source.setPassword(password());
        source.setConnectionProperties(connectionProperties());
        dataSource = source;
        jdbc = new JdbcTemplate(source);
        dsl = DSL.using(source, SQLDialect.POSTGRES, new Settings()
                .withRenderMapping(new RenderMapping().withSchemata(
                        new MappedSchema().withInput("public").withOutput(SCHEMA))));
    }

    @BeforeEach
    void resetRows() {
        jdbc.execute("""
                truncate table infrastructure.outbox_events, policy.audit_records, notification.notification_delivery, notification.notification_event,
                    timeline.apply_command, artifacts.artifact_pin, timeline.timeline_revision_parent, timeline.timeline_revision_ref,
                    timeline.timeline_revision, timeline.timeline_snapshot, timeline.project_revision_counter, identity.project,
                    artifacts.artifact, identity.tenant cascade
                """);
        jdbc.update("insert into identity.tenant(id,name,status,created_at) values (?,'A','ACTIVE',now())", TENANT);
        jdbc.update("insert into identity.project(id,tenant_id,name,created_at) values (?,?,'Batch',now())",
                PROJECT, TENANT);

        // The previous fixture used a label without an Artifact. A persisted
        // clip now pins a tenant/project-owned source and its exact digest.
        for (String kind : List.of("VIDEO", "AUDIO")) {
            jdbc.update("""
                    insert into artifacts.artifact(id,tenant_id,project_id,content_digest,byte_length,
                        media_type,artifact_kind,state,schema_version,created_at)
                    values (?,?,?,?,1024,?,'SOURCE_MEDIA','AVAILABLE',1,now())
                    """, "batch-" + kind, TENANT, PROJECT, ("VIDEO".equals(kind) ? "b" : "c").repeat(64), kind);
        }

        digester = new TimelineContentDigester();
        eventRouter = new OutboxEventRouter(List.of(new TimelineOutboxEvents()));
        outbox = org.mockito.Mockito.spy(new OutboxEventService(dsl, 3,
                new PostgresNotificationService(jdbc), eventRouter));
        authorization = new StubAuthorization();
        var revisions = BatchRevisionFixture.connect(dsl, digester, authorization, outbox);
        saveService = revisions.saves();
        var revisionQueries = revisions.queries();
        labels = revisions.labels();
        var sourceValidation = new TimelineSourceValidation() {
            @Override
            public ValidationResult validate(MediaStreamSourceBinding binding) {
                return new ValidationResult(true, List.of());
            }

            @Override
            public ValidationResult validate(MediaStreamSourceBinding binding, String expectedTenantId,
                                             String expectedProjectId,
                                             com.example.platform.timeline.canonical.TrackType expectedTrackType) {
                return new ValidationResult(true, List.of());
            }
        };
        domain = new TimelineBatchTargetDomain(saveService, revisionQueries, sourceValidation,
                new InternalTimelineValidationService(), null, (tenant, project, artifact, digest) -> {
                    if (TENANT.equals(tenant) && PROJECT.equals(project) && "n41-source".equals(artifact.value())
                            && digest.canonicalValue().equals("a".repeat(64))) {
                        var duration = time("8/1");
                        var raster = new ArtifactSourceFacts.NativePictureRaster(640, 480, true);
                        return java.util.Optional.of(new ArtifactSourceFacts(duration, List.of(new ArtifactSourceFacts.Stream(
                                "video-stream", ArtifactSourceFacts.Kind.VIDEO, duration, "4:3", false, null, null, null, raster))));
                    }
                    if (!TENANT.equals(tenant) || !PROJECT.equals(project) || !"f1-replacement".equals(artifact.value())
                            || !digest.canonicalValue().equals("b".repeat(64))) return java.util.Optional.empty();
                    var duration = time("8/1");
                    return java.util.Optional.of(new com.example.platform.artifact.contract.ArtifactSourceFacts(duration,
                            List.of(new com.example.platform.artifact.contract.ArtifactSourceFacts.Stream("audio-stream",
                                    com.example.platform.artifact.contract.ArtifactSourceFacts.Kind.AUDIO, duration))));
                }, (tenant, project, placement, pins) -> false);
        batch = new CanonicalBatchInvocationService(domain, authorization);
    }

    @Test
    void moveAndTrimCommitAsExactlyOneRevisionWithOrderedProvenance() {
        TimelineRevision base = saveRevision(twoClipDocument());
        OperationRequest move = move(base, "clip-a", "2/1");
        OperationRequest trim = trim(base, "clip-a", "3/1");
        String batchId = "batch-move-trim";
        BatchCommitResult result = commit(batchId, base, move, trim, "ordered edit");

        assertEquals(BatchCommitResult.APPLIED, result.status());
        assertNotEquals(base.revisionId(), result.newRevisionId());
        assertEquals(base.revisionId(), result.parentRevisionId());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        assertEquals(result.newRevisionId(), head());
        assertEquals(base.revisionId(), parentOf(result.newRevisionId()));

        Map<String, Object> command = jdbc.queryForMap(
                "select command_domain, plan_digest, status, result_status from timeline.apply_command where apply_command_id = ?",
                batchId);
        assertEquals("OPERATION_BATCH", command.get("command_domain"));
        assertEquals(result.batchDigest(), command.get("plan_digest"));
        assertEquals("COMPLETED", command.get("status"));
        assertEquals("APPLIED", command.get("result_status"));

        Map<String, Object> revision = jdbc.queryForMap(
                "select message, change_summary_json from timeline.timeline_revision where id = ?",
                result.newRevisionId());
        assertEquals("ordered edit", revision.get("message"));
        String provenance = (String) revision.get("change_summary_json");
        assertNotNull(provenance);
        assertTrue(provenance.contains("\"formatVersion\":\"operation-batch-provenance-v1\""));
        assertTrue(provenance.contains("\"definitionId\":\"timeline.move\""));
        assertTrue(provenance.contains("\"definitionId\":\"timeline.trim\""));
        assertTrue(provenance.indexOf("timeline.move") < provenance.indexOf("timeline.trim"),
                "provenance must preserve step order");
        assertTrue(provenance.contains("\"batchDigest\":\"" + result.batchDigest() + "\""));

        TimelineDocument committed = saveService.findPayloadDocument(TENANT, result.newRevisionId())
                .orElseThrow();
        TimelineClip clip = committed.getTracks().get(0).clips().get(0);
        assertEquals(MediaTime.ofRational(2, 1), clip.getStartTime());
        assertEquals(MediaTime.ofRational(3, 1), clip.getEndTime());
    }

    @Test
    void replacingVideoTransitionCommitsOneRevisionAndPreservesTheOtherCutAndParentEffects() {
        var base = replacementFixture(true);
        var original = saveService.findPayloadDocument(TENANT, base.revisionId()).orElseThrow();
        var dissolve = clipRequest(OperationDefinition.V3.CREATE_CROSS_DISSOLVE, base, "clip-a",
                new OperationParameters.TransitionCreateParameters("replace-me", "clip-b", time("25/24")));
        var remove = deleteVerticalPush(base);
        var first = commit("replace-video", base, remove, dissolve, null);
        assertEquals(BatchCommitResult.APPLIED, first.status());
        assertEquals(base.revisionId(), first.parentRevisionId());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        var saved = saveService.findById(TENANT, first.newRevisionId());
        var document = saveService.findPayloadDocument(TENANT, saved.revisionId()).orElseThrow();
        assertEquals(base.semanticContext().effectReference(), saved.semanticContext().effectReference());
        String outsideTransitions = """
                select (doc.payload_json::jsonb - 'transitions')::text
                from timeline.timeline_revision rev
                join timeline.timeline_snapshot doc on doc.id = rev.snapshot_id
                where rev.id = ?
                """;
        assertEquals(jdbc.queryForObject(outsideTransitions, String.class, base.revisionId()),
                jdbc.queryForObject(outsideTransitions, String.class, saved.revisionId()));
        var other = original.getTransitions().stream().filter(t -> t.transitionId().equals("other-cut"))
                .findFirst().orElseThrow();
        assertTrue(document.getTransitions().contains(other));
        assertTrue(document.getTransitions().contains(CanonicalTransition.cutDissolve("replace-me", "clip-a", "clip-b", time("25/24"))));
        assertEquals(2, document.getTransitions().size());
        var target = new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main");
        var request = new OperationBatchRequest("replace-video", target, base.revisionId(), List.of(remove, dissolve), null);
        var replay = batch.commit(request, OperationBatchContext.apply("replace-video", mutation().actor(), null, "test", first.batchDigest()));
        assertTrue(replay.replayed());
        assertEquals(saved.revisionId(), replay.newRevisionId());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void replacementCannotReuseTheSameTransitionIdOnADifferentTrackAtTheSameTime() {
        var base = replacementFixture(false);
        var crossed = clipRequest(OperationDefinition.V3.CREATE_CROSS_DISSOLVE, base, "clip-c",
                new OperationParameters.TransitionCreateParameters("replace-me", "clip-d", time("25/24")));
        var failure = assertThrows(BatchException.class, () -> commit("replace-wrong-cut", base, deleteVerticalPush(base), crossed, null));
        assertEquals(BatchErrorCode.FINAL_VALIDATION_FAILED, failure.code());
        assertTrue(failure.getMessage().contains("original shared cut"));
        assertEquals(base.revisionId(), head());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
        assertEquals(VerticalPushDirection.DOWN,
                saveService.findPayloadDocument(TENANT, head()).orElseThrow().getTransitions().getFirst().verticalPushDirection());
    }

    @Test
    void transitionPasteBatchCreatesAndReplacesInOneEffectPreservingRevision() {
        var base = replacementFixture(false, true);
        var initial = saveService.findPayloadDocument(TENANT, base.revisionId()).orElseThrow();
        var create = clipRequest(OperationDefinition.V3.CREATE_VERTICAL_PUSH, base, "clip-c",
                new OperationParameters.VerticalPushCreateParameters("new-push", "clip-d", time("25/24"),
                        VerticalPushDirection.DOWN, WipeCurve.SMOOTHSTEP));
        var replacement = clipRequest(OperationDefinition.V3.CREATE_CROSS_DISSOLVE, base, "clip-a",
                new OperationParameters.TransitionCreateParameters("replace-me", "clip-b", time("25/24")));
        var operations = List.of(create, deleteVerticalPush(base), replacement);
        var applied = commitMany("transition-paste-batch", base, operations, null);
        assertEquals(BatchCommitResult.APPLIED, applied.status());
        assertEquals(base.revisionId(), applied.parentRevisionId());
        var saved = saveService.findById(TENANT, applied.newRevisionId());
        var doc = saveService.findPayloadDocument(TENANT, saved.revisionId()).orElseThrow();
        assertEquals(base.semanticContext().effectReference(), saved.semanticContext().effectReference());
        assertEquals(digester.digest(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                        initial.getTracks(), initial.getMetadata(), initial.getAudioMix(),
                        initial.getSemanticRelationships(), initial.getTextElements(), doc.getTransitions(), initial.getAutomations())),
                digester.digest(doc));
        assertEquals(Set.of(CanonicalTransition.cutDissolve("replace-me", "clip-a", "clip-b", time("25/24")),
                CanonicalTransition.verticalPush("new-push", "clip-c", "clip-d", time("25/24"),
                        VerticalPushDirection.DOWN, WipeCurve.SMOOTHSTEP),
                CanonicalTransition.cutDissolve("control-cut", "clip-e", "clip-f", time("1/1"))),
                Set.copyOf(doc.getTransitions()));
        var request = new OperationBatchRequest("transition-paste-batch",
                new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                base.revisionId(), operations, null);
        var replay = batch.commit(request, OperationBatchContext.apply("transition-paste-batch",
                mutation().actor(), null, "test", applied.batchDigest()));
        assertTrue(replay.replayed());
        assertEquals(saved.revisionId(), replay.newRevisionId());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void removingTwoVideoTransitionsPreservesTheOtherCutAndThePinnedEffectOnReplayAndRestore() {
        var base = replacementFixture(true, true);
        var before = saveService.findPayloadDocument(TENANT, base.revisionId()).orElseThrow();
        var removals = List.of(deleteVerticalPush(base), deleteDissolve(base, "other-cut"));
        var request = temporaryTransitionBatch("remove-two-video-transitions", base, removals);
        var actor = mutation().actor();
        var plan = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        assertEquals(2, plan.steps().size());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));

        var context = OperationBatchContext.apply(request.batchId(), actor, null, "test", plan.batchDigest());
        var first = batch.commit(request, context);
        assertEquals(BatchCommitResult.APPLIED, first.status());
        assertEquals(2, first.outcomes().size());
        var saved = saveService.findById(TENANT, first.newRevisionId());
        var expected = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, before.getTracks(),
                before.getMetadata(), before.getAudioMix(), before.getSemanticRelationships(), before.getTextElements(),
                List.of(CanonicalTransition.cutDissolve("control-cut", "clip-e", "clip-f", time("1/1"))), before.getAutomations());
        assertEquals(digester.digest(expected), saved.semanticContext().timelineContentDigest());
        assertEquals(base.semanticContext().effectReference(), saved.semanticContext().effectReference());
        var replay = batch.commit(request, context);
        assertTrue(replay.replayed());
        assertEquals(first.newRevisionId(), replay.newRevisionId());
        assertEquals(first.outcomes(), replay.outcomes());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));

        var undone = saveService.findById(TENANT, applyPrepared(restoreRequest("undo-batch-removal", saved, base)).newRevisionId());
        assertEquals(base.semanticContext(), undone.semanticContext());
        var redone = saveService.findById(TENANT, applyPrepared(restoreRequest("redo-batch-removal", undone, saved)).newRevisionId());
        assertEquals(saved.semanticContext(), redone.semanticContext());
        assertEquals(4, count("timeline.timeline_revision"));
        assertEquals(3, count("timeline.apply_command"));
    }

    @Test
    void aMissingSecondVideoTransitionDoesNotCommitTheFirstRemoval() {
        var base = replacementFixture(true, true);
        var error = assertThrows(BatchException.class, () -> commitMany("remove-with-missing-transition", base,
                List.of(deleteVerticalPush(base), deleteDissolve(base, "missing-transition")), null));
        assertEquals(1, error.stepIndex());
        assertEquals(base.revisionId(), head());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
    }

    private static OperationRequest deleteDissolve(TimelineRevision revision, String id) {
        var op = OperationDefinition.V3.DELETE_CROSS_DISSOLVE;
        return new OperationRequest(op.definitionId(), op.version(), new OperationTargetRequest.TransitionTargetRequest(id),
                new OperationParameters.TransitionDeleteParameters(id), revision.revisionId(), hash(revision), null);
    }

    @Test
    void anotherCreateCannotHideAReplacementThatMovesTheOriginalIdToADifferentCut() {
        var base = replacementFixture(false, true);
        var create = clipRequest(OperationDefinition.V3.CREATE_CROSS_DISSOLVE, base, "clip-c",
                new OperationParameters.TransitionCreateParameters("replace-me", "clip-d", time("25/24")));
        var unrelated = clipRequest(OperationDefinition.V3.CREATE_CROSS_DISSOLVE, base, "clip-a",
                new OperationParameters.TransitionCreateParameters("new-at-old-cut", "clip-b", time("1/1")));
        var error = assertThrows(BatchException.class, () -> commitMany("batch-wrong-cut", base,
                List.of(deleteVerticalPush(base), unrelated, create), null));
        assertEquals(BatchErrorCode.FINAL_VALIDATION_FAILED, error.code());
        assertTrue(error.getMessage().contains("original shared cut"));
        assertEquals(base.revisionId(), head());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
    }

    @Test
    void baselineTransitionEndingDeletedMatchesSingleDeleteAndKeepsPinnedEffects() {
        var base = replacementFixture(false, true);
        var request = temporaryTransitionBatch("baseline-three-step-delete", base,
                List.of(deleteVerticalPush(base), recreateBaselinePush(base, "clip-a", "clip-b"), deleteVerticalPush(base)));
        var actor = mutation().actor();
        var plan = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        assertEquals(3, plan.steps().size());
        assertFalse(plan.noOp());
        assertEquals(0, count("timeline.apply_command"));
        var context = OperationBatchContext.apply(request.batchId(), actor, null, "test", plan.batchDigest());
        var first = batch.commit(request, context);
        assertEquals(BatchCommitResult.APPLIED, first.status());
        assertEquals(3, first.outcomes().size());
        var deleted = saveService.findById(TENANT, first.newRevisionId());
        assertEquals(base.semanticContext().effectReference(), deleted.semanticContext().effectReference());
        assertTrue(saveService.findPayloadDocument(TENANT, deleted.revisionId()).orElseThrow().getTransitions()
                .stream().noneMatch(t -> t.transitionId().equals("replace-me")));
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        var replay = batch.commit(request, context);
        assertTrue(replay.replayed());
        assertEquals(first.newRevisionId(), replay.newRevisionId());
        assertEquals(first.newContentHash(), replay.newContentHash());
        assertEquals(first.batchDigest(), replay.batchDigest());
        assertEquals(first.outcomes(), replay.outcomes());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));

        var restored = saveService.findById(TENANT,
                applyPrepared(restoreRequest("restore-before-single-delete", deleted, base)).newRevisionId());
        assertEquals(base.semanticContext(), restored.semanticContext());
        var single = commit("baseline-single-delete", restored, deleteVerticalPush(restored), null);
        var payload = "select doc.payload_json::jsonb::text from timeline.timeline_revision rev "
                + "join timeline.timeline_snapshot doc on doc.id = rev.snapshot_id where rev.id = ?";
        assertEquals(jdbc.queryForObject(payload, String.class, single.newRevisionId()),
                jdbc.queryForObject(payload, String.class, first.newRevisionId()));
        assertEquals(first.newContentHash(), single.newContentHash());
        assertEquals(deleted.semanticContext(), saveService.findById(TENANT, single.newRevisionId()).semanticContext());
    }

    @Test
    void baselineTransitionCanSurviveRepeatedCyclesAtItsExactOriginalCut() {
        var base = replacementFixture(false, true);
        var create = recreateBaselinePush(base, "clip-a", "clip-b");
        var applied = commitMany("baseline-four-step-cycle", base,
                List.of(deleteVerticalPush(base), create, deleteVerticalPush(base), create), null);
        assertEquals(4, applied.outcomes().size());
        var saved = saveService.findById(TENANT, applied.newRevisionId());
        assertEquals(base.semanticContext().effectReference(), saved.semanticContext().effectReference());
        var transition = saveService.findPayloadDocument(TENANT, saved.revisionId()).orElseThrow().getTransitions()
                .stream().filter(t -> t.transitionId().equals("replace-me")).findFirst().orElseThrow();
        assertEquals(CanonicalTransition.verticalPush("replace-me", "clip-a", "clip-b", time("3/4"),
                VerticalPushDirection.UP, WipeCurve.LINEAR), transition);
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void repeatedCycleCannotConcealACrossCutMoveOrCommitTheOtherEdit() {
        var base = replacementFixture(false, true);
        var request = temporaryTransitionBatch("baseline-cycle-wrong-cut", base,
                List.of(deleteVerticalPush(base), recreateBaselinePush(base, "clip-a", "clip-b"),
                        deleteVerticalPush(base), updateControlTransition(base), recreateBaselinePush(base, "clip-c", "clip-d")));
        var before = saveService.findPayloadDocument(TENANT, base.revisionId()).orElseThrow();
        var error = assertThrows(BatchException.class, () -> batch.preview(request,
                OperationBatchContext.preview(mutation().actor(), "test")));
        assertEquals(BatchErrorCode.FINAL_VALIDATION_FAILED, error.code());
        assertTrue(error.getMessage().contains("original shared cut"));
        assertEquals(base.revisionId(), head());
        assertEquals(base.semanticContext(), saveService.findById(TENANT, head()).semanticContext());
        assertEquals(digester.digest(before), digester.digest(saveService.findPayloadDocument(TENANT, head()).orElseThrow()));
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
    }

    private OperationRequest recreateBaselinePush(TimelineRevision base, String outgoing, String incoming) {
        return clipRequest(OperationDefinition.V3.CREATE_VERTICAL_PUSH, base, outgoing,
                new OperationParameters.VerticalPushCreateParameters("replace-me", incoming, time("3/4"),
                        VerticalPushDirection.UP, WipeCurve.LINEAR));
    }

    @Test
    void temporaryTransitionPreviewAndApplyKeepHeadAndReplayTheDurableNoOp() {
        var base = replacementFixture(false, true);
        var request = temporaryTransitionBatch("temp-created-and-deleted", base,
                List.of(createTemporaryPush(base), deleteTemporaryPush(base)));
        var actor = mutation().actor();
        var preview = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        assertTrue(preview.noOp());
        assertEquals(hash(base), preview.finalCandidateHash());
        assertEquals(2, preview.steps().size());
        assertEquals(0, count("timeline.apply_command"));
        var context = OperationBatchContext.apply(request.batchId(), actor, null, "test", preview.batchDigest());
        var first = batch.commit(request, context);
        assertEquals(BatchCommitResult.NO_OP, first.status());
        assertEquals(hash(base), first.newContentHash());
        assertNull(first.newRevisionId());
        assertFalse(first.replayed());
        assertEquals(base.revisionId(), head());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        assertEquals("NO_OP", jdbc.queryForObject("select result_status from timeline.apply_command where apply_command_id = ?",
                String.class, request.batchId()));
        var replay = batch.commit(request, context);
        assertTrue(replay.replayed());
        assertEquals(first.batchDigest(), replay.batchDigest());
        assertEquals(first.newContentHash(), replay.newContentHash());
        assertEquals(first.outcomes(), replay.outcomes());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void temporaryTransitionDoesNotMaskAnEffectiveEditOrLoseThePinnedParentEffects() {
        var base = replacementFixture(false, true);
        var edit = updateControlTransition(base);
        var request = temporaryTransitionBatch("temp-with-effective-edit", base,
                List.of(createTemporaryPush(base), edit, deleteTemporaryPush(base)));
        var actor = mutation().actor();
        var preview = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        assertFalse(preview.noOp());
        assertEquals(3, preview.steps().size());
        var context = OperationBatchContext.apply(request.batchId(), actor, null, "test", preview.batchDigest());
        var first = batch.commit(request, context);
        assertEquals(BatchCommitResult.APPLIED, first.status());
        assertEquals(base.revisionId(), first.parentRevisionId());
        var accepted = saveService.findById(TENANT, first.newRevisionId());
        assertEquals(base.semanticContext().effectReference(), accepted.semanticContext().effectReference());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        var replay = batch.commit(request, context);
        assertTrue(replay.replayed());
        assertEquals(first.newRevisionId(), replay.newRevisionId());
        assertEquals(first.newContentHash(), replay.newContentHash());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));

        var restored = saveService.findById(TENANT,
                applyPrepared(restoreRequest("temp-restore-control", accepted, base)).newRevisionId());
        assertEquals(base.semanticContext(), restored.semanticContext());
        var control = commit("temp-control-edit-only", restored, updateControlTransition(restored), null);
        var payload = "select doc.payload_json::jsonb::text from timeline.timeline_revision rev "
                + "join timeline.timeline_snapshot doc on doc.id = rev.snapshot_id where rev.id = ?";
        assertEquals(jdbc.queryForObject(payload, String.class, control.newRevisionId()),
                jdbc.queryForObject(payload, String.class, first.newRevisionId()));
        assertEquals(first.newContentHash(), control.newContentHash());
        assertEquals(accepted.semanticContext(), saveService.findById(TENANT, control.newRevisionId()).semanticContext());
    }

    @Test
    void temporaryRecognitionDoesNotBypassAnInvalidIntermediateOperation() {
        var base = replacementFixture(false, true);
        var request = temporaryTransitionBatch("temp-invalid-order", base,
                List.of(deleteTemporaryPush(base), createTemporaryPush(base)));
        var failure = assertThrows(BatchException.class, () ->
                batch.preview(request, OperationBatchContext.preview(mutation().actor(), "test")));
        assertEquals(Integer.valueOf(0), failure.stepIndex());
        assertEquals(base.revisionId(), head());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
    }

    private OperationBatchRequest temporaryTransitionBatch(String id, TimelineRevision base,
                                                          List<OperationRequest> operations) {
        return new OperationBatchRequest(id, new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                base.revisionId(), operations, null);
    }

    private OperationRequest createTemporaryPush(TimelineRevision base) {
        return clipRequest(OperationDefinition.V3.CREATE_VERTICAL_PUSH, base, "clip-c",
                new OperationParameters.VerticalPushCreateParameters("temporary-T", "clip-d", time("25/24"),
                        VerticalPushDirection.DOWN, WipeCurve.SMOOTHSTEP));
    }

    private static OperationRequest deleteTemporaryPush(TimelineRevision base) {
        var op = OperationDefinition.V3.DELETE_VERTICAL_PUSH;
        return new OperationRequest(op.definitionId(), op.version(), new OperationTargetRequest.TransitionTargetRequest("temporary-T"),
                new OperationParameters.TransitionDeleteParameters("temporary-T"), base.revisionId(), hash(base), null);
    }

    private static OperationRequest updateControlTransition(TimelineRevision base) {
        var op = OperationDefinition.V3.UPDATE_CROSS_DISSOLVE;
        return new OperationRequest(op.definitionId(), op.version(), new OperationTargetRequest.TransitionTargetRequest("control-cut"),
                new OperationParameters.TransitionUpdateParameters("control-cut", time("3/4")),
                base.revisionId(), hash(base), null);
    }

    private static OperationRequest deleteVerticalPush(TimelineRevision revision) {
        var op = OperationDefinition.V3.DELETE_VERTICAL_PUSH;
        return new OperationRequest(op.definitionId(), op.version(), new OperationTargetRequest.TransitionTargetRequest("replace-me"),
                new OperationParameters.TransitionDeleteParameters("replace-me"), revision.revisionId(), hash(revision), null);
    }

    @Test
    void spatialTransformAndFeatheredLayerShareOneReceiptAndKeepTheSibling() {
        var base = replacementFixture(true);
        var mapper = new TimelineBatchCommandMapper();
        var target = new TimelineBatchCommand.Target("clip-a", null, null, null, null);
        var t = new com.example.platform.timeline.semantics.effect.VideoTransform(560000, 520000, 800000, 750000,
                12000000, 0, 1000000, 0, 1000000, 1000000,
                new com.example.platform.timeline.semantics.effect.VideoTransform.Pivot(500000, 500000, false, false));
        var transform = new TimelineOperationStep("timeline.clip.transform.set", target,
                new com.fasterxml.jackson.databind.ObjectMapper().convertValue(t, new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {}));
        var layer = new com.example.platform.timeline.semantics.effect.PictureLayer(
                new com.example.platform.timeline.semantics.effect.PictureLayer.Mask(
                    com.example.platform.timeline.semantics.effect.PictureLayer.Shape.ELLIPSE, 500000,500000,650000,520000,8000000,85000,false),
                com.example.platform.timeline.semantics.effect.PictureLayer.Blend.SCREEN);
        var mask = new TimelineOperationStep("timeline.clip.picture-layer.set", target, layer.parameters());
        var before = saveService.findPayloadDocument(TENANT, base.revisionId()).orElseThrow();
        long revisions = count("timeline.timeline_revision"), commands = count("timeline.apply_command");
        var invalid = new TimelineOperationStep(mask.definitionId(), new TimelineBatchCommand.Target("absent",null,null,null,null), layer.parameters());
        var rejected = mapper.toBatchRequest(TENANT,PROJECT,new TimelineBatchCommand("bad-pair",base.revisionId(),hash(base),null,List.of(transform,invalid)));
        var failure = assertThrows(BatchException.class, () -> applyPrepared(rejected));
        assertEquals(1, failure.stepIndex(), failure::getMessage);
        assertEquals(revisions, count("timeline.timeline_revision"));
        assertEquals(commands, count("timeline.apply_command"));
        var request = mapper.toBatchRequest(TENANT,PROJECT,new TimelineBatchCommand("valid-pair",base.revisionId(),hash(base),null,List.of(transform,mask)));
        var actor = mutation().actor();
        var plan = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        var confirm = OperationBatchContext.apply(request.batchId(), actor, null, "test", plan.batchDigest());
        var pending = assertThrows(BatchException.class, () -> batch.replayCompleted(request, confirm));
        assertEquals(BatchErrorCode.COMMAND_ID_CONFLICT, pending.code());
        assertEquals(commands, count("timeline.apply_command"));
        var result = applyPrepared(request);
        var after = saveService.findPayloadDocument(TENANT,result.newRevisionId()).orElseThrow();
        var edited = after.getTracks().getFirst().clips().getFirst();
        assertEquals(t,edited.getTransform());
        assertEquals(layer,com.example.platform.timeline.semantics.effect.PictureLayer.forEffects(edited.getEffects()));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals(json.valueToTree(before.getTracks().getFirst().clips().get(1)),json.valueToTree(after.getTracks().getFirst().clips().get(1)));
        assertEquals(revisions + 1,count("timeline.timeline_revision"));
        var recovered = batch.replayCompleted(request, confirm);
        assertTrue(recovered.replayed());
        assertEquals(result.newRevisionId(), recovered.newRevisionId());
        assertEquals(result.newContentHash(), recovered.newContentHash());
        assertEquals(result.batchDigest(), recovered.batchDigest());
        assertTrue(applyPrepared(request).replayed());
        assertEquals(commands + 1,count("timeline.apply_command"));
    }

    private TimelineRevision replacementFixture(boolean withOther) {
        return replacementFixture(withOther, false);
    }

    private TimelineRevision replacementFixture(boolean withOther, boolean withThird) {
        String pin = "a".repeat(64);
        jdbc.update("""
                insert into artifacts.artifact(id,tenant_id,project_id,content_digest,byte_length,
                    media_type,artifact_kind,state,schema_version,created_at)
                values ('n41-source',?,?,?,1024,'VIDEO','SOURCE_MEDIA','AVAILABLE',1,now())
                """, TENANT, PROJECT, pin);
        var track = new TimelineTrack("video-main", "Upper", TrackType.VIDEO,
                List.of(replacementClip(pin, "clip-a", 0, 3), replacementClip(pin, "clip-b", 3, 5)));
        var other = new TimelineTrack("video-other", "Lower", TrackType.VIDEO,
                List.of(replacementClip(pin, "clip-c", 0, 3), replacementClip(pin, "clip-d", 3, 5)));
        var push = CanonicalTransition.verticalPush("replace-me", "clip-a", "clip-b", time("25/24"),
                VerticalPushDirection.DOWN, WipeCurve.SMOOTHSTEP);
        List<CanonicalTransition> transitions = withOther
                ? List.of(push, CanonicalTransition.cutDissolve("other-cut", "clip-c", "clip-d", time("1/1"))) : List.of(push);
        var tracks = new java.util.ArrayList<>(List.of(track, other));
        if (withThird) {
            tracks.add(new TimelineTrack("video-control", "Control", TrackType.VIDEO,
                    List.of(replacementClip(pin, "clip-e", 0, 3), replacementClip(pin, "clip-f", 3, 5))));
            var all = new java.util.ArrayList<>(transitions);
            all.add(CanonicalTransition.cutDissolve("control-cut", "clip-e", "clip-f", time("1/1")));
            transitions = all;
        }
        var doc = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, tracks,
                TimelineMetadata.empty(), AudioMix.EMPTY, List.of(), List.of(), transitions, List.of());
        return withOther || withThird ? saveWithEffects(doc, null, List.of(blur("n41-blur", "4"))) : saveRevision(doc);
    }

    private static TimelineClip replacementClip(String pin, String id, long start, long end) {
        return new TimelineClip(id, "video-stream", "n41-source", pin,
                MediaTime.ofRational(start, 1), MediaTime.ofRational(end, 1), MediaTime.ZERO,
                MediaTime.ofRational(end - start, 1), "MEDIA_STREAM", ConstantRateTemporalMapping.identity());
    }

    @Test
    void laterStepFailureWritesNoRevisionAndKeepsHead() {
        TimelineRevision base = saveRevision(twoClipDocument());
        OperationRequest move = move(base, "clip-a", "2/1");
        OperationRequest deleteMissing = delete(base, "clip-missing");
        BatchException failure = assertThrows(BatchException.class,
                () -> commit("batch-fail", base, move, deleteMissing, null));

        assertEquals(1, failure.stepIndex());
        assertTrue(failure.code() == BatchErrorCode.STEP_RESOLUTION_FAILED
                || failure.code() == BatchErrorCode.STEP_PLAN_FAILED);
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
        assertEquals(base.revisionId(), head());
    }

    @Test
    void intermediateCandidateValidationRejectsTheWholeBatch() {
        TimelineRevision base = saveRevision(twoClipDocument());
        OperationRequest overlappingMove = move(base, "clip-a", "7/1");
        BatchException failure = assertThrows(BatchException.class,
                () -> commit("batch-overlap", base, overlappingMove, null));

        assertEquals(BatchErrorCode.STEP_VALIDATION_FAILED, failure.code());
        assertEquals(0, failure.stepIndex());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
    }

    @Test
    void staleExpectedHeadLosesTheRefCasWithoutWriting() {
        TimelineRevision base = saveRevision(twoClipDocument());
        commit("batch-first", base, move(base, "clip-a", "1/1"), null);
        assertEquals(2, count("timeline.timeline_revision"));

        BatchException failure = assertThrows(BatchException.class,
                () -> commit("batch-stale", base, move(base, "clip-a", "2/1"), null));
        assertEquals(BatchErrorCode.STALE_BASE_REVISION, failure.code());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void guardedPreviewBindsVersionPresenceAndBatchIdentityWhileExactReplaySurvivesLabelSave() {
        var base = saveRevision(twoClipDocument());
        saveLabel(base, 0, "INTERVIEW");
        var request = labelGuardedBatch(base, "guarded-id", 1);
        var digest = previewDigest(request);
        var oldPlan = labelGuardedBatch(base, "guarded-id", null);
        assertNotEquals(digest, previewDigest(oldPlan));

        for (var changed : List.of(oldPlan, labelGuardedBatch(base, "guarded-id", 2),
                labelGuardedBatch(base, "other-id", 1))) {
            assertEquals(BatchErrorCode.PLAN_CHANGED,
                    assertThrows(BatchException.class, () -> submit(changed, digest)).code());
        }
        assertEquals(base.revisionId(), head());
        assertEquals(0, count("timeline.apply_command"));

        var accepted = submit(request, digest);
        saveLabel(base, 1, "OTHER");
        var replay = submit(request, digest);
        assertTrue(replay.replayed());
        assertEquals(accepted.newRevisionId(), replay.newRevisionId());
        assertEquals(accepted.newContentHash(), replay.newContentHash());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        assertEquals(2, count("timeline.revision_shot_labels"));

        var differentActor = CanonicalActor.user("other-actor", TENANT, Set.of("EDITOR"), "test");
        assertEquals(BatchErrorCode.COMMAND_ID_CONFLICT, assertThrows(BatchException.class,
                () -> batch.commit(request, OperationBatchContext.apply(request.batchId(), differentActor,
                        null, "test", digest))).code());
        var changed = labelGuardedBatch(base, request.batchId(), 2);
        assertEquals(BatchErrorCode.COMMAND_ID_CONFLICT, assertThrows(BatchException.class,
                () -> submit(changed, previewDigest(changed))).code());
    }

    @Test
    void reviewedStepBasisBindsTheDigestAndSurvivesReplayWithoutEnteringTheSnapshot() {
        var base = saveRevision(twoClipDocument());
        saveLabel(base, 0, "INTERVIEW");
        var legacy = labelGuardedBatch(base, "reviewed-proposal", 1);
        var policy = new ProposalBasis.VersionedReference("versioned-policy", 4, "a".repeat(64));
        var evidence = new ProposalBasis(1, ProposalBasis.Source.GENERATED, ProposalBasis.LabelOrigin.SAVED,
                1, null, null, policy);
        var request = new OperationBatchRequest(legacy.batchId(), legacy.target(), legacy.baseRevisionId(), legacy.operations(),
                null, 1, List.of(evidence));
        String digest = previewDigest(request);
        assertNotEquals(digest, previewDigest(legacy));
        var changed = new OperationBatchRequest(legacy.batchId(), legacy.target(), legacy.baseRevisionId(), legacy.operations(),
                null, 1, List.of(new ProposalBasis(0, evidence.source(), evidence.labelOrigin(), 1, null, null, policy)));
        for (var different : List.of(legacy, changed, labelGuardedBatch(base, legacy.batchId(), null))) {
            assertEquals(BatchErrorCode.PLAN_CHANGED,
                    assertThrows(BatchException.class, () -> submit(different, digest)).code());
        }
        assertThrows(IllegalArgumentException.class, () -> new OperationBatchRequest(legacy.batchId(), legacy.target(),
                legacy.baseRevisionId(), legacy.operations(), null, null, List.of(evidence)));
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));

        var accepted = submit(request, digest);
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        String audit = jdbc.queryForObject("select change_summary_json::text from timeline.timeline_revision where id = ?",
                String.class, accepted.newRevisionId());
        var trace = BatchCommitProvenance.proposalTrace(audit).orElseThrow();
        assertEquals(accepted.batchId(), trace.batchId());
        assertEquals(digest, trace.batchDigest());
        assertEquals(accepted.newContentHash(), trace.finalCandidateHash());
        assertNull(trace.steps().getFirst().proposalBasis());
        assertEquals(evidence, trace.steps().getLast().proposalBasis());
        assertFalse(canonicalSnapshot(accepted.newRevisionId()).contains("versioned-policy"));

        saveLabel(base, 1, "OTHER");
        var replay = submit(request, digest);
        assertTrue(replay.replayed());
        assertEquals(accepted.newRevisionId(), replay.newRevisionId());
        assertEquals(accepted.newContentHash(), replay.newContentHash());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void labelSaveEnforcesTheRevisionVersionActorAndIdempotencyBoundary() {
        var base = saveRevision(twoClipDocument());
        var revision = base.revisionId();
        String before = canonicalSnapshot(revision);
        var document = new TimelineShotLabels.Document(TimelineShotLabels.SCHEMA, PROJECT, revision, hash(base),
                EditorialVocabulary.historical(), List.of(new TimelineShotLabels.Shot("video-main", "clip-a", "INTERVIEW")));
        UUID id = UUID.randomUUID();
        var request = new TimelineShotLabels.Save(id, 0, document);
        for (var bad : List.of(new TimelineShotLabels.Save(null, 0, document),
                new TimelineShotLabels.Save(id, null, document), new TimelineShotLabels.Save(id, -1, document),
                new TimelineShotLabels.Save(id, 0, null))) {
            assertThrows(IllegalArgumentException.class, () -> labels.save(TENANT, PROJECT, revision, ACTOR, bad));
        }
        assertThrows(IllegalArgumentException.class, () -> labels.save(TENANT, PROJECT, "wrong-revision", ACTOR, request));
        assertTrue(labels.save("other-tenant", PROJECT, revision, ACTOR, request).isEmpty());
        assertEquals(0, count("timeline.revision_shot_labels"));
        var first = labels.save(TENANT, PROJECT, revision, ACTOR, request).orElseThrow();
        assertFalse(first.conflict());
        assertEquals(1, first.saved().version());
        assertEquals(first.saved(), labels.load(TENANT, PROJECT, revision, hash(base), null).orElseThrow());
        assertEquals(first, labels.save(TENANT, PROJECT, revision, ACTOR, request).orElseThrow());
        var changed = new TimelineShotLabels.Document(TimelineShotLabels.SCHEMA, PROJECT, revision, hash(base),
                EditorialVocabulary.historical(), List.of(new TimelineShotLabels.Shot("video-main", "clip-a", "OTHER")));
        for (var rejected : List.of(new TimelineShotLabels.Save(id, 0, changed),
                new TimelineShotLabels.Save(id, 1, changed), new TimelineShotLabels.Save(UUID.randomUUID(), 0, changed))) {
            assertTrue(labels.save(TENANT, PROJECT, revision, ACTOR, rejected).orElseThrow().conflict());
        }
        assertTrue(labels.save(TENANT, PROJECT, revision, "other-actor", request).orElseThrow().conflict());
        assertTrue(labels.load("other-tenant", PROJECT, revision, hash(base), null).isEmpty());
        assertEquals(1, count("timeline.revision_shot_labels"));
        assertEquals(before, canonicalSnapshot(revision));
    }

    @Test
    void versionedVocabularyKeepsTheOldLabelPayloadAndCanonicalRevisionIntact() {
        var base = saveRevision(twoClipDocument());
        String canonical = canonicalSnapshot(base.revisionId());
        String old = """
                [{"trackId":"video-main","clipId":"clip-a","label":"INTERVIEW"}]
                """;
        jdbc.update("""
                insert into timeline.revision_shot_labels(tenant_id, project_id, revision_id, label_version, save_id, saved_by, shots)
                values(?, ?, ?, 1, ?, ?, cast(? as jsonb))
                """, TENANT, PROJECT, base.revisionId(), UUID.randomUUID(), ACTOR, old);
        String stored = jdbc.queryForObject("""
                select shots::text from timeline.revision_shot_labels where tenant_id=? and project_id=? and revision_id=? and label_version=1
                """, String.class, TENANT, PROJECT, base.revisionId());
        var historical = labels.load(TENANT, PROJECT, base.revisionId(), hash(base), 1).orElseThrow();
        assertEquals(EditorialVocabulary.historical(), historical.document().vocabulary());
        assertEquals("INTERVIEW", historical.document().shots().getFirst().label());

        var custom = new EditorialVocabulary("ensemble-roles", 7, List.of(new EditorialVocabulary.Role("lead-singer", "Visible performer.")));
        var document = new TimelineShotLabels.Document(TimelineShotLabels.SCHEMA, PROJECT, base.revisionId(), hash(base),
                custom, List.of(new TimelineShotLabels.Shot("video-main", "clip-a", "lead-singer")));
        var request = new TimelineShotLabels.Save(UUID.randomUUID(), 1, document);
        var appended = labels.save(TENANT, PROJECT, base.revisionId(), ACTOR, request).orElseThrow();
        assertFalse(appended.conflict());
        assertEquals(2, appended.saved().version());
        assertEquals(document, appended.saved().document());
        assertEquals(appended, labels.save(TENANT, PROJECT, base.revisionId(), ACTOR, request).orElseThrow());
        assertEquals(appended.saved(), labels.load(TENANT, PROJECT, base.revisionId(), hash(base), null).orElseThrow());
        assertEquals(stored, jdbc.queryForObject("""
                select shots::text from timeline.revision_shot_labels where tenant_id=? and project_id=? and revision_id=? and label_version=1
                """, String.class, TENANT, PROJECT, base.revisionId()));
        assertEquals(canonical, canonicalSnapshot(base.revisionId()));
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
        assertEquals(2, count("timeline.revision_shot_labels"));
    }

    @Test
    void guardedApplyWaitingBehindLabelSaveRejectsWithoutClaimOrTimelineWrite() throws Exception {
        competeForLabelScope(true);
    }

    @Test
    void labelSaveWaitingBehindGuardedApplySeesCommittedTimelineAndReplayRemainsExact() throws Exception {
        competeForLabelScope(false);
    }

    private void competeForLabelScope(boolean labelsFirst) throws Exception {
        var base = saveRevision(twoClipDocument());
        saveLabel(base, 0, "INTERVIEW");
        var request = labelGuardedBatch(base, "overlap", 1);
        var digest = previewDigest(request);
        String initial = canonicalSnapshot(base.revisionId());
        java.util.concurrent.Callable<Object> edit = () -> {
            try {
                return submit(request, digest);
            } catch (BatchException failure) {
                return failure.code();
            }
        };
        java.util.concurrent.Callable<Object> relabel = () -> saveLabel(base, 1, "OTHER");

        // Hold the production lock from a third connection. Queue the two real
        // writer calls in a known order and confirm both are blocked on that row.
        try (var executor = Executors.newFixedThreadPool(2); var gate = dataSource.getConnection()) {
            gate.setAutoCommit(false);
            try {
                int gatePid = ((org.postgresql.PGConnection) gate).getBackendPID();
                BatchRevisionFixture.lockLabels(DSL.using(gate, SQLDialect.POSTGRES), TENANT, PROJECT, base.revisionId());
                var first = executor.submit(labelsFirst ? relabel : edit);
                int firstPid = awaitScopeWaiter(gatePid, -1);
                var second = executor.submit(labelsFirst ? edit : relabel);
                int secondPid = awaitScopeWaiter(firstPid, firstPid);
                assertNotEquals(firstPid, secondPid);
                assertFalse(first.isDone());
                assertFalse(second.isDone());
                assertEquals(base.revisionId(), head());
                assertEquals(1, count("timeline.revision_shot_labels"));
                gate.commit();
                var firstResult = first.get(15, TimeUnit.SECONDS);
                var secondResult = second.get(15, TimeUnit.SECONDS);
                assertEquals(2, labels.load(TENANT, PROJECT, base.revisionId(), hash(base), null)
                        .orElseThrow().version());
                assertEquals(initial, canonicalSnapshot(base.revisionId()));
                if (labelsFirst) {
                    assertEquals(2, firstResult);
                    assertEquals(BatchErrorCode.SHOT_LABEL_VERSION_CHANGED, secondResult);
                    assertEquals(base.revisionId(), head());
                    assertEquals(initial, canonicalSnapshot(head()));
                    assertEquals(1, count("timeline.timeline_revision"));
                    assertEquals(0, count("timeline.apply_command"));
                } else {
                    var applied = (BatchCommitResult) firstResult;
                    assertEquals(2, secondResult);
                    assertEquals(applied.newRevisionId(), head());
                    assertNotEquals(initial, canonicalSnapshot(head()));
                    assertEquals(2, count("timeline.timeline_revision"));
                    assertEquals(1, count("timeline.apply_command"));
                    assertTrue(submit(request, digest).replayed());
                    assertEquals(2, count("timeline.timeline_revision"));
                    assertEquals(1, count("timeline.apply_command"));
                    assertEquals(2, count("timeline.revision_shot_labels"));
                }
                System.out.printf("N67_F1_SCOPE_LOCK winner=%s blocker_pid=%d first_waiter_pid=%d second_waiter_pid=%d first=%s second=%s%n",
                        labelsFirst ? "label-save" : "first-apply", gatePid, firstPid, secondPid,
                        labelsFirst ? "label-v2" : "applied", labelsFirst ? secondResult : "label-v2");
            } finally {
                gate.rollback();
            }
        }
    }

    private int awaitScopeWaiter(int blockingPid, int excludePid) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            var matches = jdbc.queryForList("""
                    select pid from pg_stat_activity
                    where datname=current_database() and wait_event_type='Lock'
                      and lower(query) like '%for no key update%'
                      and ?=any(pg_blocking_pids(pid)) and pid<>?
                    """, Integer.class, blockingPid, excludePid);
            if (!matches.isEmpty()) return matches.getFirst();
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("no shot-label scope waiter behind backend " + blockingPid);
    }

    private String canonicalSnapshot(String revisionId) {
        return jdbc.queryForObject("""
                select s.payload_json from timeline.timeline_revision r
                join timeline.timeline_snapshot s on r.snapshot_id=s.id and r.project_id=s.project_id and r.tenant_id=s.tenant_id
                where r.tenant_id=? and r.project_id=? and r.id=?
                """, String.class, TENANT, PROJECT, revisionId);
    }

    private int saveLabel(TimelineRevision base, int expected, String label) {
        var document = new TimelineShotLabels.Document(TimelineShotLabels.SCHEMA, PROJECT, base.revisionId(), hash(base),
                EditorialVocabulary.historical(), List.of(new TimelineShotLabels.Shot("video-main", "clip-a", label)));
        var result = labels.save(TENANT, PROJECT, base.revisionId(), expected == 0 ? ACTOR : "other-actor",
                new TimelineShotLabels.Save(UUID.randomUUID(), expected, document)).orElseThrow();
        assertFalse(result.conflict());
        assertEquals(expected + 1, result.saved().version());
        return result.saved().version();
    }

    private static OperationBatchRequest labelGuardedBatch(TimelineRevision base, String batchId, Integer version) {
        var target = new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main");
        return new OperationBatchRequest(batchId, target, base.revisionId(),
                List.of(move(base, "clip-a", "1/1"), move(base, "clip-b", "1/1")), null, version);
    }

    private String previewDigest(OperationBatchRequest request) {
        return batch.preview(request, OperationBatchContext.preview(mutation().actor(), "test")).batchDigest();
    }

    private BatchCommitResult submit(OperationBatchRequest request, String digest) {
        return batch.commit(request,
                OperationBatchContext.apply(request.batchId(), mutation().actor(), null, "test", digest));
    }

    @Test
    void concurrentWritersProduceOneRevisionAndOneCasLoser() throws Exception {
        TimelineRevision base = saveRevision(twoClipDocument());
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Object> attempt = () -> {
                ready.countDown();
                start.await(10, TimeUnit.SECONDS);
                try {
                    return commit("batch-concurrent-" + UUID.randomUUID(), base,
                            move(base, "clip-a", "1/1"), null);
                } catch (BatchException failure) {
                    return failure;
                }
            };
            var first = executor.submit(attempt);
            var second = executor.submit(attempt);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            Object firstResult = first.get(30, TimeUnit.SECONDS);
            Object secondResult = second.get(30, TimeUnit.SECONDS);
            long applied = (firstResult instanceof BatchCommitResult ? 1 : 0)
                    + (secondResult instanceof BatchCommitResult ? 1 : 0);
            long stale = (firstResult instanceof BatchException f
                    && f.code() == BatchErrorCode.STALE_BASE_REVISION ? 1 : 0)
                    + (secondResult instanceof BatchException f
                    && f.code() == BatchErrorCode.STALE_BASE_REVISION ? 1 : 0);
            assertEquals(1, applied);
            assertEquals(1, stale);
        }
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void sameBatchIdAndFingerprintReplaysTheCommittedRevision() {
        TimelineRevision base = saveRevision(twoClipDocument());
        OperationRequest move = move(base, "clip-a", "2/1");
        String batchId = "batch-replay";
        BatchCommitResult first = commit(batchId, base, move, null);
        BatchCommitResult second = commit(batchId, base, move, null);

        assertEquals(first.newRevisionId(), second.newRevisionId());
        assertTrue(second.replayed());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void sameBatchIdWithDifferentContentConflicts() {
        TimelineRevision base = saveRevision(twoClipDocument());
        String batchId = "batch-conflict";
        commit(batchId, base, move(base, "clip-a", "1/1"), null);

        BatchException failure = assertThrows(BatchException.class,
                () -> commit(batchId, base, move(base, "clip-a", "2/1"), null));
        assertEquals(BatchErrorCode.COMMAND_ID_CONFLICT, failure.code());
        assertEquals(2, count("timeline.timeline_revision"));
    }

    @Test
    void cancellingOperationsProduceSemanticNoOpWithoutRevision() {
        TimelineRevision base = saveRevision(twoClipDocument());
        BatchCommitResult result = commit("batch-noop", base,
                moveAbsolute(base, "clip-a", 2), moveAbsolute(base, "clip-a", 0), null);

        assertEquals(BatchCommitResult.NO_OP, result.status());
        assertNull(result.newRevisionId());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        assertEquals("NO_OP", jdbc.queryForObject(
                "select result_status from timeline.apply_command where apply_command_id = 'batch-noop'",
                String.class));
        assertEquals(base.revisionId(), head());
    }

    @Test
    void unauthorizedActorWritesNothing() {
        TimelineRevision base = saveRevision(twoClipDocument());
        authorization.allow = false;
        BatchException failure = assertThrows(BatchException.class,
                () -> commit("batch-denied", base, move(base, "clip-a", "1/1"), null));

        assertEquals(BatchErrorCode.AUTHORIZATION_DENIED, failure.code());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
    }

    @Test
    void removeTextElementResolvesItsIdentityAndCommitsOneRevision() throws Exception {
        var doc = twoClipDocument();
        var element = new com.fasterxml.jackson.databind.ObjectMapper().readValue("""
                {"id":"title","start":{"numerator":0,"denominator":1},"duration":{"numerator":1,"denominator":1},
                 "styledText":{"content":"Title","semanticRuns":[],"styleRuns":[],"paragraphStyle":{
                    "alignment":"START","justification":"NONE","lineHeight":{"form":"RATIO","value":{"numerator":1,"denominator":1}},
                    "wrapPolicy":"WRAP","baseDirection":"AUTO","lineBreakPolicy":"STANDARD"}},
                 "frame":{"widthConstraint":{"numerator":100,"denominator":1},"horizontalAlignment":"START",
                    "verticalAlignment":"TOP","wrapBehavior":"WRAP","overflowBehavior":"CLIP"},
                 "fallbackPolicy":{"defaultChain":["Arial"],"scriptOverrides":[],"languageOverrides":[],"emojiChain":[]},
                 "resolvedFontRuns":[]}
                """, com.example.platform.timeline.canonical.TextElement.class);
        TimelineRevision base = saveRevision(new TimelineDocument(doc.getSchemaVersion(), doc.getTracks(), doc.getMetadata(),
                doc.getAudioMix(), doc.getSemanticRelationships(), List.of(element), doc.getTransitions(), doc.getAutomations()));
        OperationRequest remove = new OperationRequest(OperationDefinition.V1.REMOVE_TEXT_ELEMENT.definitionId(),
                OperationDefinition.V1.REMOVE_TEXT_ELEMENT.version(),
                new OperationTargetRequest.TextElementTargetRequest(PROJECT, element.id()),
                new OperationParameters.RemoveTextElementParameters(element.id()), base.revisionId(), hash(base), null);
        var result = commit("text-remove", base, remove, null);
        assertEquals(2, count("timeline.timeline_revision"));
        assertTrue(saveService.findPayloadDocument(TENANT, result.newRevisionId()).orElseThrow().getTextElements().isEmpty());
        assertEquals(element.id(), saveService.findPayloadDocument(TENANT, base.revisionId())
                .orElseThrow().getTextElements().getFirst().id());
    }

    @Test
    void splitThenMoveAndTrimRightClipInOneBatch() {
        TimelineRevision base = saveRevision(twoClipDocument());
        OperationRequest split = new OperationRequest(
                OperationDefinition.V3.SPLIT_CLIP.definitionId(),
                OperationDefinition.V3.SPLIT_CLIP.version(),
                new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                        new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("clip-a"))),
                        SelectionSpec.ExpansionPolicy.EXACT),
                new OperationParameters.SplitParameters(TimelineClipId.of("clip-a-right"),
                        MediaTime.ofRational(2, 1)),
                base.revisionId(), hash(base), null);
        OperationRequest moveRight = new OperationRequest(
                OperationDefinition.V1.MOVE.definitionId(),
                OperationDefinition.V1.MOVE.version(),
                new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                        new SelectionSpec.ExplicitObjectSelection(
                                List.of(TimelineClipId.of("clip-a-right"))),
                        SelectionSpec.ExpansionPolicy.EXACT),
                new OperationParameters.MoveParameters(MediaTime.ofRational(3, 1), true),
                base.revisionId(), hash(base), null);
        OperationRequest trimRight = new OperationRequest(
                OperationDefinition.V1.TRIM.definitionId(),
                OperationDefinition.V1.TRIM.version(),
                new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                        new SelectionSpec.ExplicitObjectSelection(
                                List.of(TimelineClipId.of("clip-a-right"))),
                        SelectionSpec.ExpansionPolicy.EXACT),
                new OperationParameters.TrimParameters(
                        OperationParameters.TrimParameters.TrimEdge.END, MediaTime.ofRational(1, 1)),
                base.revisionId(), hash(base), null);

        BatchCommitResult result = commitThree("batch-split-move-trim", base, split, moveRight, trimRight);

        assertEquals(BatchCommitResult.APPLIED, result.status());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(result.newRevisionId(), head());
        TimelineDocument committed = saveService.findPayloadDocument(TENANT, result.newRevisionId())
                .orElseThrow();
        List<TimelineClip> clips = committed.getTracks().get(0).clips();
        assertEquals(List.of("clip-a", "clip-a-right", "clip-b"),
                clips.stream().map(clip -> clip.getClipId().value()).toList());
        TimelineClip left = clips.get(0);
        TimelineClip right = clips.get(1);
        assertEquals(MediaTime.ofRational(0, 1), left.getStartTime());
        assertEquals(MediaTime.ofRational(2, 1), left.getEndTime());
        assertEquals(MediaTime.ofRational(2, 1), left.getTrimEnd());
        assertEquals(MediaTime.ofRational(3, 1), right.getStartTime());
        assertEquals(MediaTime.ofRational(4, 1), right.getEndTime());
        assertEquals(MediaTime.ofRational(2, 1), right.getTrimStart());
        assertEquals(MediaTime.ofRational(3, 1), right.getTrimEnd());
    }

    @Test
    void splitAtClipBoundaryFailsWithoutWriting() {
        TimelineRevision base = saveRevision(twoClipDocument());
        OperationRequest split = new OperationRequest(
                OperationDefinition.V3.SPLIT_CLIP.definitionId(),
                OperationDefinition.V3.SPLIT_CLIP.version(),
                new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                        new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("clip-a"))),
                        SelectionSpec.ExpansionPolicy.EXACT),
                new OperationParameters.SplitParameters(TimelineClipId.of("clip-a-right"),
                        MediaTime.ofRational(0, 1)),
                base.revisionId(), hash(base), null);

        BatchException failure = assertThrows(BatchException.class,
                () -> commit("batch-split-boundary", base, split, null));

        assertEquals(BatchErrorCode.STEP_PLAN_FAILED, failure.code());
        assertEquals(0, failure.stepIndex());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
    }

    @Test
    void groupCreateAndRemoveInOneBatchIsSemanticNoOp() {
        TimelineRevision base = saveRevision(twoClipDocument());
        OperationRequest create = new OperationRequest(
                OperationDefinition.V1.CREATE_GROUP.definitionId(),
                OperationDefinition.V1.CREATE_GROUP.version(),
                new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                        new SelectionSpec.ExplicitObjectSelection(List.of(
                                TimelineClipId.of("clip-a"), TimelineClipId.of("clip-b"))),
                        SelectionSpec.ExpansionPolicy.EXACT),
                new OperationParameters.CreateGroupParameters(GroupId.of("group-1"),
                        List.of(TimelineClipId.of("clip-a"), TimelineClipId.of("clip-b"))),
                base.revisionId(), hash(base), null);
        OperationRequest remove = new OperationRequest(
                OperationDefinition.V1.REMOVE_GROUP.definitionId(),
                OperationDefinition.V1.REMOVE_GROUP.version(),
                new OperationTargetRequest.GroupTargetRequest(GroupId.of("group-1")),
                new OperationParameters.NoParameters(),
                base.revisionId(), hash(base), null);

        BatchCommitResult result = commit("batch-group", base, create, remove, null);

        assertEquals(BatchCommitResult.NO_OP, result.status());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        assertEquals(base.revisionId(), head());
    }

    @Test
    void trimAndRateCannotLeaveTheSecondClipWithAnOutOfRangeLocalAnchor() {
        var doc = twoClipDocument();
        var sync = SyncRelationship.of(TimelineClipId.of("clip-a"), MediaTime.ZERO,
                TimelineClipId.of("clip-b"), time("3/1"));
        var base = saveRevision(new TimelineDocument(doc.getSchemaVersion(), doc.getTracks(), doc.getMetadata(),
                doc.getAudioMix(), List.of(sync)));
        var rate = clipRequest(OperationDefinition.V1.SET_TEMPORAL_RATE, base, "clip-b",
                new OperationParameters.SetTemporalRateParameters(
                        new com.example.platform.timeline.semantics.clip.MediaClip.Rational(2, 1)));
        for (var edit : List.of(rate, trim(base, "clip-b", "2/1"))) {
            var failure = assertThrows(BatchException.class,
                    () -> commit("sync-" + edit.definitionId().value(), base, edit, null));
            assertEquals(BatchErrorCode.STEP_PLAN_FAILED, failure.code());
            assertEquals(base.revisionId(), head());
            assertEquals(1, count("timeline.timeline_revision"));
            assertEquals(0, count("timeline.apply_command"));
        }
        var saved = commit("sync-valid", base, trim(base, "clip-b", "1/1"), null);
        var reloaded = saveService.findPayloadDocument(TENANT, saved.newRevisionId()).orElseThrow();
        assertEquals(time("9/1"), reloaded.getTracks().getFirst().clips().get(1).getEndTime());
        assertEquals(List.of(sync), reloaded.getSemanticRelationships());
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void syncTargetMismatchCannotClaimACommandAndReversedInputKeepsBothOffsets() {
        var base = saveRevision(twoClipDocument());
        var a = TimelineClipId.of("clip-a");
        var b = TimelineClipId.of("clip-b");
        var expected = SyncRelationship.of(a, time("1/1"), b, time("3/1"));
        var parameters = new OperationParameters.CreateSyncParameters(b, time("3/1"), a, time("1/1"));
        var create = OperationDefinition.V1.CREATE_SYNC;
        var mismatch = new OperationRequest(create.definitionId(), create.version(),
                new OperationTargetRequest.SyncTargetRequest("SYNC(clip-a,other)"), parameters,
                base.revisionId(), hash(base), null);
        assertEquals(BatchErrorCode.STEP_PLAN_FAILED, assertThrows(BatchException.class,
                () -> commit("sync-pair", base, mismatch, null)).code());
        assertEquals(base.revisionId(), head());
        assertEquals(0, count("timeline.apply_command"));
        var request = new OperationRequest(create.definitionId(), create.version(),
                new OperationTargetRequest.SyncTargetRequest(expected.identityKey()), parameters,
                base.revisionId(), hash(base), null);
        var saved = commit("sync-pair", base, request, null);
        assertEquals(List.of(expected), saveService.findPayloadDocument(TENANT, saved.newRevisionId())
                .orElseThrow().getSemanticRelationships());
        assertTrue(commit("sync-pair", base, request, null).replayed());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void syncCreateAndRemoveInOneBatchIsSemanticNoOp() {
        TimelineRevision base = saveRevision(twoClipDocument());
        TimelineClipId endpointA = TimelineClipId.of("clip-a");
        TimelineClipId endpointB = TimelineClipId.of("clip-b");
        String identityKey = SyncRelationship.of(endpointA, MediaTime.ZERO,
                endpointB, MediaTime.ZERO).identityKey();
        OperationRequest create = new OperationRequest(
                OperationDefinition.V1.CREATE_SYNC.definitionId(),
                OperationDefinition.V1.CREATE_SYNC.version(),
                new OperationTargetRequest.SyncTargetRequest(identityKey),
                new OperationParameters.CreateSyncParameters(endpointA, MediaTime.ZERO,
                        endpointB, MediaTime.ZERO),
                base.revisionId(), hash(base), null);
        OperationRequest remove = new OperationRequest(
                OperationDefinition.V1.REMOVE_SYNC.definitionId(),
                OperationDefinition.V1.REMOVE_SYNC.version(),
                new OperationTargetRequest.SyncTargetRequest(identityKey),
                new OperationParameters.NoParameters(),
                base.revisionId(), hash(base), null);

        BatchCommitResult result = commit("batch-sync", base, create, remove, null);

        assertEquals(BatchCommitResult.NO_OP, result.status());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void audioGainBatchCommitsOneRevision() {
        TimelineRevision base = saveRevision(twoClipDocumentWithAudio());
        OperationRequest gain = new OperationRequest(
                OperationDefinition.V1.SET_AUDIO_GAIN.definitionId(),
                OperationDefinition.V1.SET_AUDIO_GAIN.version(),
                new OperationTargetRequest.AudioTargetRequest(
                        AudioMixInput.of("video-main", "clip-a")),
                new OperationParameters.AudioGainParameters(new AudioGain(0.5)),
                base.revisionId(), hash(base), null);

        BatchCommitResult result = commit("batch-audio", base, gain, null);

        assertEquals(BatchCommitResult.APPLIED, result.status());
        assertEquals(2, count("timeline.timeline_revision"));
        TimelineDocument committed = saveService.findPayloadDocument(TENANT, result.newRevisionId())
                .orElseThrow();
        assertEquals(0.5, committed.getAudioMix().routes().get(0).gain().linear());
    }

    @Test
    void noOpCannotClaimACommandForAnotherTenant() {
        var base = saveRevision(twoClipDocument());
        var ref = com.example.platform.timeline.revisioncommand.RevisionRef.main(TENANT, PROJECT);
        var wrong = new com.example.platform.timeline.api.revision.TimelineRevisionCommands.RevisionWriteCommand(
                "foreign-no-op", "a".repeat(64), "b".repeat(64), "OPERATION_BATCH", "another-tenant");
        var rejection = assertThrows(IllegalArgumentException.class, () ->
                saveService.recordNoOpCommand(mutation(), ref, base.revisionId(), hash(base), wrong));
        assertTrue(rejection.getMessage().contains("target tenant"));
        assertEquals(0, count("timeline.apply_command"));
        assertEquals(1, count("timeline.timeline_revision"));
    }

    @Test
    void semanticNoOpReplayReturnsTheCompletedNoOpCommand() {
        TimelineRevision base = saveRevision(twoClipDocument());
        String batchId = "batch-noop-replay";
        BatchCommitResult first = commit(batchId, base,
                moveAbsolute(base, "clip-a", 2), moveAbsolute(base, "clip-a", 0), null);
        BatchCommitResult second = commit(batchId, base,
                moveAbsolute(base, "clip-a", 2), moveAbsolute(base, "clip-a", 0), null);

        assertEquals(BatchCommitResult.NO_OP, first.status());
        assertEquals(BatchCommitResult.NO_OP, second.status());
        assertTrue(second.replayed());
        assertNull(second.newRevisionId());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void predecessorRestoreVerifiesTheStoredDigestThenCommitsTheProjectedDocumentOnce() {
        var source = revisionWithEffect(null, "4");
        var base = revisionWithEffect(source.revisionId(), "99");
        var id = BatchRevisionFixture.predecessor(dsl, TENANT, PROJECT, source, 100,
                "timeline-1.0", "timeline-1.0", true);
        var prior = saveService.findById(TENANT, id);
        assertNotEquals(hash(source), hash(prior));
        String sql = """
                select r.content_hash, r.schema_version, s.payload_json, s.schema_version as snapshot_version
                from timeline.timeline_revision r join timeline.timeline_snapshot s on r.snapshot_id=s.id
                where r.id=? and r.tenant_id=? and r.project_id=?
                """;
        var original = jdbc.queryForMap(sql, id, TENANT, PROJECT);
        var request = restoreRequest("restore-predecessor", base, prior);
        var actor = mutation().actor();
        var preview = batch.preview(request, OperationBatchContext.preview(actor, "prior"));
        assertFalse(preview.noOp());
        assertEquals(hash(source), preview.finalCandidateHash());
        var confirmation = OperationBatchContext.apply(request.batchId(), actor, null, "prior", preview.batchDigest());
        var applied = batch.commit(request, confirmation);
        var restored = saveService.findById(TENANT, applied.newRevisionId());
        assertEquals(TimelineDocument.CURRENT_SCHEMA_VERSION, restored.timelineSchemaVersion());
        assertEquals(source.semanticContext(), restored.semanticContext());
        assertEquals(base.revisionId(), parentOf(head()));
        assertEquals(restored.revisionId(), head());
        var replay = batch.commit(request, confirmation);
        assertTrue(replay.replayed());
        assertEquals(restored.revisionId(), replay.newRevisionId());
        assertEquals(1, count("timeline.apply_command"));
        assertEquals(1, eventCount("timeline.restored"));
        assertEquals(original, jdbc.queryForMap(sql, id, TENANT, PROJECT));
        assertEquals(prior.semanticContext(), saveService.findById(TENANT, id).semanticContext());
    }

    @Test
    void mismatchedOrUnboundHistoricalPayloadCannotBecomeARestoreSource() {
        var source = revisionWithEffect(null, "4");
        String previous = "timeline-1.0", current = TimelineDocument.CURRENT_SCHEMA_VERSION;
        String wrongRow = BatchRevisionFixture.predecessor(dsl, TENANT, PROJECT, source, 101, current, previous, true);
        String wrongPayload = BatchRevisionFixture.predecessor(dsl, TENANT, PROJECT, source, 102, current, current, true);
        String unbound = BatchRevisionFixture.predecessor(dsl, TENANT, PROJECT, source, 103, previous, previous, false);
        for (var id : List.of(wrongRow, wrongPayload, unbound)) {
            assertThrows(IllegalStateException.class, () -> saveService.findRestoreSource(PROJECT, TENANT, id));
        }
        assertEquals(source.revisionId(), head());
        assertEquals(0, count("timeline.apply_command"));
        assertEquals(0, eventCount("timeline.restored"));
    }

    @Test
    void restoreEffectOnlyChangeAndReplayPublishExactlyOneScopedFact() {
        TimelineRevision a = revisionWithEffect(null, "4");
        TimelineRevision b = revisionWithEffect(a.revisionId(), "99");
        assertEquals(hash(a), hash(b));
        assertNotEquals(a.semanticContext().revisionSemanticDigest(), b.semanticContext().revisionSemanticDigest());
        var request = restoreRequest("restore-effect-only", b, a);
        var actor = mutation().actor();
        var preview = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        assertEquals(hash(a), preview.finalCandidateHash());
        assertEquals(false, preview.noOp());
        assertEquals("APPLIED", preview.outcomes().getFirst().status());
        var context = OperationBatchContext.apply(request.batchId(), actor, null, "test", preview.batchDigest());
        var result = batch.commit(request, context);
        assertEquals(BatchCommitResult.APPLIED, result.status());
        assertEquals(result.newRevisionId(), head());
        assertEquals(b.revisionId(), parentOf(result.newRevisionId()));
        var c = saveService.findById(TENANT, result.newRevisionId());
        assertEquals(a.semanticContext(), c.semanticContext());
        assertEquals(3, count("timeline.timeline_revision"));
        var replay = batch.commit(request, context);
        assertTrue(replay.replayed());
        assertEquals(c.revisionId(), replay.newRevisionId());
        assertEquals(3, count("timeline.timeline_revision"));
        var events = jdbc.queryForList("""
                select event_version, aggregate_id, aggregate_type, payload
                from infrastructure.outbox_events where event_type='timeline.restored'
                """);
        assertEquals(1, events.size());
        var row = events.getFirst();
        assertEquals(2, ((Number) row.get("event_version")).intValue());
        var fact = (TimelineRestoredEvent) eventRouter.decode("timeline.restored", 2,
                (String) row.get("aggregate_type"), (String) row.get("aggregate_id"), row.get("payload").toString()).payload();
        assertEquals(c.revisionId(), fact.newRevisionId());
        assertEquals(a.revisionId(), fact.restoredFromRevisionId());
        assertEquals(TENANT, fact.tenantId());
        assertEquals(PROJECT, fact.projectId());
        assertEquals(ACTOR, fact.authorUserId());
    }

    @Test
    void restoreIdenticalCompleteSemanticsIsNoOpEvenWithDifferentSnapshotHandles() {
        TimelineRevision a = revisionWithEffect(null, "4");
        TimelineRevision b = revisionWithEffect(a.revisionId(), "4");
        assertNotEquals(a.semanticContext().effectReference().snapshotId(), b.semanticContext().effectReference().snapshotId());
        assertEquals(a.semanticContext().revisionSemanticDigest(), b.semanticContext().revisionSemanticDigest());
        var request = restoreRequest("restore-equal-effect", b, a);
        var actor = mutation().actor();
        var preview = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        assertTrue(preview.noOp());
        assertEquals("NO_OP", preview.outcomes().getFirst().status());
        var result = batch.commit(request, OperationBatchContext.apply(
                request.batchId(), actor, null, "test", preview.batchDigest()));
        assertEquals(BatchCommitResult.NO_OP, result.status());
        assertEquals(b.revisionId(), head());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(0, eventCount("timeline.restored"));
    }

    @Test
    void restoreEventAppendFailureRollsBackRevisionHeadCommandAndOutbox() {
        TimelineRevision a = revisionWithEffect(null, "4");
        TimelineRevision b = revisionWithEffect(a.revisionId(), "99");
        var request = restoreRequest("restore-effect-rollback", b, a);
        var actor = mutation().actor();
        var preview = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        int created = eventCount("timeline.revision.created");
        long snapshots = count("timeline.timeline_snapshot");
        org.mockito.Mockito.doAnswer(call -> {
            assertNotNull(call.callRealMethod());
            DSLContext transaction = call.getArgument(1);
            assertEquals(1, transaction.fetchOne("select count(*) from infrastructure.outbox_events where event_type='timeline.restored'")
                    .get(0, Integer.class));
            throw new IllegalStateException("injected failure after restore outbox insert");
        }).when(outbox).appendInTransaction(org.mockito.ArgumentMatchers.argThat(
                item -> item.type() == TimelineOutboxEvents.RESTORED), org.mockito.ArgumentMatchers.any());

        var failure = assertThrows(IllegalStateException.class, () -> batch.commit(request, OperationBatchContext.apply(
                request.batchId(), actor, null, "test", preview.batchDigest())));
        assertEquals("injected failure after restore outbox insert", failure.getMessage());
        assertEquals(b.revisionId(), head());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(snapshots, count("timeline.timeline_snapshot"));
        assertEquals(0, count("timeline.apply_command"));
        assertEquals(0, eventCount("timeline.restored"));
        assertEquals(created, eventCount("timeline.revision.created"));
    }

    private int eventCount(String type) {
        return jdbc.queryForObject("select count(*) from infrastructure.outbox_events where event_type=?", Integer.class, type);
    }

    private OperationBatchRequest restoreRequest(String id, TimelineRevision base, TimelineRevision source) {
        return restoreRequest(id, base, source, "main");
    }

    private OperationBatchRequest restoreRequest(String id, TimelineRevision base, TimelineRevision source, String refId) {
        var definition = OperationDefinition.V3.RESTORE_REVISION;
        var step = new OperationRequest(definition.definitionId(), definition.version(),
                new OperationTargetRequest.TimelineTargetRequest(PROJECT),
                new OperationParameters.RestoreRevisionParameters(source.revisionId()), base.revisionId(), hash(base), null);
        return new OperationBatchRequest(id, new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, refId),
                base.revisionId(), List.of(step), null);
    }

    @Test
    void namedBranchUndoRedoTraversesConfirmedVoiceoversAndReplaysWithoutMovingOriginal() {
        var fork = saveVoiceoverFork();
        var ref = new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "alternate");
        saveService.createEditingRef(mutation(), ref.refId(), fork.revisionId(), "fork-undo-redo").orElseThrow();
        var original = applyPrepared(new OperationBatchRequest("advance-original", new VersionedAggregateRef(
                "TIMELINE", TENANT, PROJECT, PROJECT, "main"), fork.revisionId(), List.of(trim(fork, "clip-a", "1/1")), null));
        var first = saveService.findById(TENANT, applyPrepared(voiceover(ref, fork, "voice-1", "1/1")).newRevisionId());
        var second = saveService.findById(TENANT, applyPrepared(voiceover(ref, first, "voice-2", "2/1")).newRevisionId());
        long rows = count("timeline.timeline_revision");
        long commands = count("timeline.apply_command");
        var undo = restoreRequest("undo-alternate", second, first, ref.refId());
        var undone = applyPrepared(undo);
        assertEquals(hash(first), undone.newContentHash());
        assertTrue(applyPrepared(undo).replayed());
        var restoredFirst = saveService.findById(TENANT, undone.newRevisionId());
        var undoAgain = applyPrepared(restoreRequest("undo-alternate-again", restoredFirst, fork, ref.refId()));
        assertEquals(hash(fork), undoAgain.newContentHash());
        var restoredFork = saveService.findById(TENANT, undoAgain.newRevisionId());
        var redoFirst = applyPrepared(restoreRequest("redo-first", restoredFork, first, ref.refId()));
        assertEquals(hash(first), redoFirst.newContentHash());
        var redone = applyPrepared(restoreRequest("redo-second", saveService.findById(TENANT, redoFirst.newRevisionId()), second, ref.refId()));
        assertEquals(hash(second), redone.newContentHash());
        assertEquals(redone.newRevisionId(), refHead(ref.refId()));
        assertEquals(original.newRevisionId(), refHead("main"));
        assertEquals(rows + 4, count("timeline.timeline_revision"));
        assertEquals(commands + 4, count("timeline.apply_command"));
    }

    private OperationBatchRequest reviewed(OperationBatchRequest edit) {
        var evidence = new ProposalBasis(0, ProposalBasis.Source.IMPORTED_PACKET, ProposalBasis.LabelOrigin.UNKNOWN,
                null, "c".repeat(64), null, null);
        return new OperationBatchRequest(edit.batchId(), edit.target(), edit.baseRevisionId(), edit.operations(),
                edit.message(), null, List.of(evidence));
    }

    @Test
    void reviewedBranchVoiceoverAndRestoreSupportUndoRedoAndRejectSiblingReceipts() {
        var fork = saveVoiceoverFork();
        var ref = new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "alternate");
        saveService.createEditingRef(mutation(), ref.refId(), fork.revisionId(), "reviewed-fork").orElseThrow();
        var sibling = saveService.findById(TENANT, applyPrepared(new OperationBatchRequest("other-branch",
                new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"), fork.revisionId(),
                List.of(trim(fork, "clip-a", "1/2")), null)).newRevisionId());
        var edit = reviewed(voiceover(ref, fork, "reviewed-voice", "1/1"));
        var saved = applyPrepared(edit);
        var voice = saveService.findById(TENANT, saved.newRevisionId());
        assertTrue(applyPrepared(edit).replayed());
        String audit = jdbc.queryForObject("select change_summary_json::text from timeline.timeline_revision where id = ?",
                String.class, saved.newRevisionId());
        assertEquals("operation-batch-provenance-v4",
                BatchCommitProvenance.proposalTrace(audit).orElseThrow().formatVersion());
        rejectVoiceoverRestore(reviewed(restoreRequest("deny-sibling", voice, sibling, ref.refId())), sibling, voice);
        long rows = count("timeline.timeline_revision");
        long commands = count("timeline.apply_command");
        var undo = reviewed(restoreRequest("reviewed-undo", voice, fork, ref.refId()));
        var undone = applyPrepared(undo);
        assertEquals(hash(fork), undone.newContentHash());
        assertTrue(applyPrepared(undo).replayed());
        var restored = saveService.findById(TENANT, undone.newRevisionId());
        var redo = reviewed(restoreRequest("reviewed-redo", restored, voice, ref.refId()));
        var redone = applyPrepared(redo);
        assertTrue(applyPrepared(redo).replayed());
        assertEquals(hash(voice), redone.newContentHash());
        assertEquals(redone.newRevisionId(), refHead(ref.refId()));
        assertEquals(sibling.revisionId(), refHead("main"));
        assertEquals(rows + 2, count("timeline.timeline_revision"));
        assertEquals(commands + 2, count("timeline.apply_command"));
    }

    @Test
    void namedBranchRejectsTrimCrossingUnrelatedEditAndSiblingRestoreWithoutWrites() {
        var fork = saveVoiceoverFork();
        var ref = new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "alternate");
        saveService.createEditingRef(mutation(), ref.refId(), fork.revisionId(), "fork-rejected").orElseThrow();
        var main = applyPrepared(new OperationBatchRequest("main-sibling", new VersionedAggregateRef(
                "TIMELINE", TENANT, PROJECT, PROJECT, "main"), fork.revisionId(), List.of(trim(fork, "clip-a", "1/2")), null));
        var sibling = saveService.findById(TENANT, main.newRevisionId());
        var voice = saveService.findById(TENANT, applyPrepared(voiceover(ref, fork, "first-voice", "1/1")).newRevisionId());
        rejectVoiceoverRestore(restoreRequest("reject-sibling", voice, sibling, ref.refId()), sibling, voice);
        var trim = applyPrepared(new OperationBatchRequest("alternate-trim", ref, voice.revisionId(),
                List.of(trim(voice, "clip-a", "1/1")), null));
        var shortened = saveService.findById(TENANT, trim.newRevisionId());
        rejectVoiceoverRestore(restoreRequest("reject-trim", shortened, voice, ref.refId()), sibling, shortened);
        var after = saveService.findById(TENANT, applyPrepared(voiceover(ref, shortened, "after-trim", "2/1")).newRevisionId());
        rejectVoiceoverRestore(restoreRequest("reject-cross-trim", after, voice, ref.refId()), sibling, after);
        // The trim is a valid baseline, but it cannot be traversed.
        assertEquals(hash(shortened), applyPrepared(restoreRequest("undo-to-trim", after, shortened, ref.refId())).newContentHash());
    }

    private void rejectVoiceoverRestore(OperationBatchRequest request, TimelineRevision main, TimelineRevision alternative) {
        long rows = count("timeline.timeline_revision");
        long commands = count("timeline.apply_command");
        var actor = mutation().actor();
        assertEquals(BatchErrorCode.REF_NOT_SUPPORTED, assertThrows(BatchException.class,
                () -> batch.preview(request, OperationBatchContext.preview(actor, "test"))).code());
        assertEquals(BatchErrorCode.REF_NOT_SUPPORTED, assertThrows(BatchException.class,
                () -> batch.commit(request, OperationBatchContext.apply(request.batchId(), actor, null, "test", "0".repeat(64)))).code());
        assertEquals(main.revisionId(), refHead("main"));
        assertEquals(alternative.revisionId(), refHead(request.target().refId()));
        assertEquals(rows, count("timeline.timeline_revision"));
        assertEquals(commands, count("timeline.apply_command"));
    }

    private TimelineRevision saveVoiceoverFork() {
        for (String name : List.of("f1-original", "f1-replacement")) {
            jdbc.update("""
                    insert into artifacts.artifact(id,tenant_id,project_id,content_digest,byte_length,
                        media_type,artifact_kind,state,schema_version,created_at)
                    values (?,?,?,?,1024,'AUDIO','SOURCE_MEDIA','AVAILABLE',1,now())
                    """, name, TENANT, PROJECT, (name.equals("f1-original") ? "a" : "b").repeat(64));
        }
        var clip = new TimelineClip("clip-a", "audio-stream", "f1-original", "a".repeat(64),
                time("1/1"), time("5/1"), MediaTime.ZERO, time("4/1"), "MEDIA_STREAM",
                ConstantRateTemporalMapping.identity());
        return saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("audio-main", "Audio", TrackType.AUDIO, List.of(clip))),
                new TimelineMetadata("voiceovers", "exact", Map.of()), null, List.of(), List.of(), List.of(), List.of()));
    }

    private OperationBatchRequest voiceover(VersionedAggregateRef ref, TimelineRevision base, String batchId, String in) {
        var parameters = new OperationParameters.ReplaceVoiceoverParameters(
                new com.example.platform.shared.identity.ArtifactId("f1-replacement"),
                com.example.platform.shared.digest.ContentDigest.sha256("b".repeat(64)),
                com.example.platform.media.domain.stream.MediaStreamId.of("audio-stream"), time(in));
        return new OperationBatchRequest(batchId, ref, base.revisionId(),
                List.of(clipRequest(OperationDefinition.V3.REPLACE_VOICEOVER, base, "clip-a", parameters)), null);
    }

    @Test
    void singleMainTrimRetainsEffectsOnSelectedAndOtherClipAndReplaysOnce() {
        var base = revisionWithEffects(null, List.of(blur("z-first", "4"), blur("a-second", "13")));
        var reference = base.semanticContext().effectReference();
        var apply = new OperationPlanApplyService(saveService,
                (tenant, project, id, digest) -> { throw new AssertionError("trim must not load placement facts"); });
        long initial = count("timeline.timeline_revision");
        long commands = count("timeline.apply_command");
        for (String clip : List.of("clip-b", "clip-a")) {
            var document = saveService.findPayloadDocument(TENANT, base.revisionId()).orElseThrow();
            var instance = OperationRequestResolver.resolve(trim(base, clip, "1/1"),
                    new OperationRequestResolver.OperationBaseContext(base.revisionId(), hash(base), document, PROJECT));
            var plan = new OperationPlanner().plan(instance, base.revisionId(), document);
            var grant = com.example.platform.operation.plan.AuthorizationDecision.allow(
                    plan.planDigest(), ACTOR, PROJECT, TENANT, "main", "test");
            var context = new ApplyContext("single-" + clip, new TargetRevisionRef("main"),
                    base.revisionId(), TENANT, mutation().actor(), grant);
            var result = apply.apply(plan, context, PROJECT, document);
            assertEquals(result.newRevisionId(), apply.apply(plan, context, PROJECT, document).newRevisionId());
            assertEquals(base.revisionId(), parentOf(result.newRevisionId()));
            base = saveService.findById(TENANT, result.newRevisionId());
            assertEquals(reference, base.semanticContext().effectReference());
            assertEquals(plan.candidateContentHash(), hash(base));
            assertEquals(base.revisionId(), refHead("main"));
        }
        assertEquals(initial + 2, count("timeline.timeline_revision"));
        assertEquals(commands + 2, count("timeline.apply_command"));
        var inherited = BatchRevisionFixture.snapshots(dsl).findById(PROJECT, TENANT, reference.snapshotId()).orElseThrow();
        EffectSemanticSnapshotCanonicalSemantics.verifySnapshotDigest(inherited);
        assertEquals(List.of("z-first", "a-second"),
                inherited.entries().stream().map(entry -> entry.effectInstanceId()).toList());
    }

    @Test
    void namedBranchTrimPreservesOrderedEffectSemanticsAndExactReplay() {
        TimelineRevision a = revisionWithEffects(null, List.of(blur("z-first", "4"), blur("a-second", "13")));
        TimelineRevision b = revisionWithEffect(a.revisionId(), "99");
        var actor = mutation().actor();
        var target = new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "alternate");
        long before = count("timeline.timeline_revision");
        saveService.createEditingRef(mutation(), "alternate", a.revisionId(), "fork-effects").orElseThrow();
        assertEquals(before, count("timeline.timeline_revision"));
        assertEquals(a.revisionId(), refHead("alternate"));
        assertEquals(b.revisionId(), refHead("main"));

        var request = new OperationBatchRequest("trim-unrelated", target, a.revisionId(),
                List.of(trim(a, "clip-b", "1/1")), null);
        var preview = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        var context = OperationBatchContext.apply(request.batchId(), actor, null, "test", preview.batchDigest());
        var result = batch.commit(request, context);
        assertEquals(BatchCommitResult.APPLIED, result.status());
        assertEquals(a.revisionId(), parentOf(result.newRevisionId()));
        assertEquals(result.newRevisionId(), refHead("alternate"));
        assertEquals(b.revisionId(), refHead("main"));
        assertEquals(before + 1, count("timeline.timeline_revision"));
        TimelineRevision c = saveService.findById(TENANT, result.newRevisionId());
        var store = BatchRevisionFixture.snapshots(dsl);
        var original = store.findById(PROJECT, TENANT, a.semanticContext().effectReference().snapshotId()).orElseThrow();
        var inherited = store.findById(PROJECT, TENANT, c.semanticContext().effectReference().snapshotId()).orElseThrow();
        assertEquals(a.semanticContext().effectReference(), c.semanticContext().effectReference());
        assertEquals(original.entries(), inherited.entries());
        assertEquals(List.of("z-first", "a-second"), inherited.entries().stream().map(entry -> entry.effectInstanceId()).toList());
        assertEquals(List.of("4", "13"), inherited.entries().stream().map(entry -> entry.parameters().getFirst().value()).toList());
        assertTrue(inherited.entries().stream().allMatch(entry -> entry.target().equals(new ClipEffectTarget("video-main", "clip-a"))));
        EffectSemanticSnapshotCanonicalSemantics.verifySnapshotDigest(inherited);
        assertNotEquals(a.semanticContext().revisionSemanticDigest(), c.semanticContext().revisionSemanticDigest());
        var clips = saveService.findPayloadDocument(TENANT, c.revisionId()).orElseThrow().getTracks().getFirst().clips();
        assertEquals(twoClipDocument().getTracks().getFirst().clips().getFirst().getEndTime(), clips.getFirst().getEndTime());
        assertEquals(MediaTime.ofRational(9, 1), clips.get(1).getEndTime());
        var replay = batch.commit(request, context);
        assertTrue(replay.replayed());
        assertEquals(c.revisionId(), replay.newRevisionId());
        assertEquals(before + 1, count("timeline.timeline_revision"));
        assertEquals(0, eventCount("timeline.restored"));

        var trimBound = new OperationBatchRequest("trim-bound", target, c.revisionId(),
                List.of(trim(c, "clip-a", "1/1")), null);
        var boundPlan = batch.preview(trimBound, OperationBatchContext.preview(actor, "test"));
        var boundResult = batch.commit(trimBound,
                OperationBatchContext.apply(trimBound.batchId(), actor, null, "test", boundPlan.batchDigest()));
        TimelineRevision d = saveService.findById(TENANT, boundResult.newRevisionId());
        assertEquals(c.revisionId(), parentOf(d.revisionId()));
        assertEquals(original.reference(), d.semanticContext().effectReference());
        assertEquals(MediaTime.ofRational(3, 1), saveService.findPayloadDocument(TENANT, d.revisionId())
                .orElseThrow().getTracks().getFirst().clips().getFirst().getEndTime());
        var invalid = new OperationBatchRequest("delete-bound", target, d.revisionId(),
                List.of(delete(d, "clip-a")), null);
        assertEquals(BatchErrorCode.FINAL_VALIDATION_FAILED, assertThrows(BatchException.class,
                () -> batch.preview(invalid, OperationBatchContext.preview(actor, "test"))).code());
        assertEquals(before + 2, count("timeline.timeline_revision"));
        assertEquals(d.revisionId(), refHead("alternate"));
        assertEquals(b.revisionId(), refHead("main"));
        System.out.printf("N02_EFFECT_PROOF a=%s b=%s c=%s d=%s parentC=%s main=%s alternate=%s "
                        + "rowsBefore=%d rowsAfterC=%d rowsAfterReplay=%d rowsAfterD=%d "
                        + "snapshot=%s digest=%s order=z-first,a-second parameters=4,13 target=video-main/clip-a%n",
                a.revisionId(), b.revisionId(), c.revisionId(), d.revisionId(), result.parentRevisionId(),
                refHead("main"), refHead("alternate"), before, before + 1, before + 1,
                count("timeline.timeline_revision"), inherited.id().value(), inherited.contentDigest());
    }

    @Test
    void confirmedTrimsAndHistoryReplayPreserveCompleteOrderedSemantics() {
        TimelineRevision a = revisionWithEffects(null, List.of(blur("z-first", "4"), blur("a-second", "13")));
        TimelineRevision b = saveService.findById(TENANT,
                commit("hist-trim-1", a, trim(a, "clip-b", "1/1"), null).newRevisionId());
        TimelineRevision c = saveService.findById(TENANT,
                commit("hist-trim-2", b, trim(b, "clip-b", "1/1"), null).newRevisionId());
        var reference = a.semanticContext().effectReference();
        assertEquals(reference, b.semanticContext().effectReference());
        assertEquals(reference, c.semanticContext().effectReference());
        var entries = BatchRevisionFixture.snapshots(dsl)
                .findById(PROJECT, TENANT, reference.snapshotId()).orElseThrow().entries();
        assertEquals(List.of("z-first", "a-second"), entries.stream().map(e -> e.effectInstanceId()).toList());
        assertEquals(List.of("4", "13"), entries.stream().map(e -> e.parameters().getFirst().value()).toList());
        assertTrue(entries.stream().allMatch(e -> e.target().equals(new ClipEffectTarget("video-main", "clip-a"))));
        var actor = mutation().actor();
        TimelineRevision cursor = c;
        long countBefore = count("timeline.timeline_revision");
        int index = 0;
        for (TimelineRevision source : List.of(b, a, b, c)) {
            var request = restoreRequest("hist-step-" + ++index, cursor, source);
            var plan = batch.preview(request, OperationBatchContext.preview(actor, "test"));
            var command = OperationBatchContext.apply(request.batchId(), actor, null, "test", plan.batchDigest());
            var result = batch.commit(request, command);
            assertEquals(BatchCommitResult.APPLIED, result.status());
            var next = saveService.findById(TENANT, result.newRevisionId());
            assertEquals(cursor.revisionId(), next.parentRevisionId());
            assertEquals(source.semanticContext(), next.semanticContext());
            assertEquals(next.revisionId(), head());
            assertEquals(countBefore + index, count("timeline.timeline_revision"));
            var reply = batch.commit(request, command);
            assertTrue(reply.replayed());
            assertEquals(next.revisionId(), reply.newRevisionId());
            assertEquals(countBefore + index, count("timeline.timeline_revision"));
            System.out.printf("N03_SEMANTICS step=%d source=%s revision=%s parent=%s digest=%s effects=%s rows=%d%n",
                    index, source.revisionId(), next.revisionId(), cursor.revisionId(),
                    next.semanticContext().revisionSemanticDigest(), reference.contentDigest(), countBefore + index);
            cursor = next;
        }
        assertEquals(4, eventCount("timeline.restored"));
    }

    @Test
    void pasteRejectsSeparateEffectBindingWithoutWriting() {
        TimelineRevision source = revisionWithEffect(null, "4");
        var def = OperationDefinition.V3.PASTE_CLIPS;
        var step = new OperationRequest(def.definitionId(), def.version(),
                new OperationTargetRequest.TimelineTargetRequest(PROJECT),
                new OperationParameters.PasteClipsParameters("video-main", List.of(TimelineClipId.of("clip-a")),
                        List.of(TimelineClipId.of("clip-new")), time("12/1")), source.revisionId(), hash(source), null);
        var request = new OperationBatchRequest("unsupported-paste", new VersionedAggregateRef("TIMELINE",
                TENANT, PROJECT, PROJECT, "main"), source.revisionId(), List.of(step), null);
        long rows = count("timeline.timeline_revision");
        var rejected = assertThrows(BatchException.class,
                () -> batch.preview(request, OperationBatchContext.preview(mutation().actor(), "test")));
        assertEquals(BatchErrorCode.STEP_RESOLUTION_FAILED, rejected.code());
        assertTrue(rejected.getMessage().contains("separate effect binding on clip clip-a"));
        assertEquals(source.revisionId(), head());
        assertEquals(rows, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
    }

    @Test
    void multiMoveRetainsParentEffectsAndWritesOneRevision() {
        var source = revisionWithEffects(null, List.of(blur("z-first", "4"), blur("a-second", "13")));
        var request = multiMoveRequest("n05-keep-effects", source);
        var actor = mutation().actor();
        var plan = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
        var context = OperationBatchContext.apply(request.batchId(), actor, null, "test", plan.batchDigest());
        var applied = batch.commit(request, context);
        assertEquals(source.revisionId(), parentOf(applied.newRevisionId()));
        assertEquals(applied.newRevisionId(), head());
        var moved = saveService.findById(TENANT, applied.newRevisionId());
        assertEquals(source.semanticContext().effectReference(), moved.semanticContext().effectReference());
        assertNotEquals(source.semanticContext().revisionSemanticDigest(), moved.semanticContext().revisionSemanticDigest());
        var replay = batch.commit(request, context);
        assertEquals(applied.newRevisionId(), replay.newRevisionId());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        System.out.printf("N05_EFFECTS source=%s moved=%s parent=%s snapshot=%s digest=%s rows=2 commands=1%n",
                source.revisionId(), moved.revisionId(), moved.parentRevisionId(),
                moved.semanticContext().effectReference().snapshotId(),
                moved.semanticContext().effectReference().contentDigest());
    }

    @Test
    void multiMoveRetainsLocalSyncAndAudioRoutes() {
        var sourceDocument = twoClipDocumentWithAudio();
        var first = TimelineClipId.of("clip-a");
        var second = TimelineClipId.of("clip-b");
        var synced = new TimelineDocument(sourceDocument.getSchemaVersion(), sourceDocument.getTracks(),
                sourceDocument.getMetadata(), sourceDocument.getAudioMix(),
                List.of(SyncRelationship.of(first, time("1/1"), second, time("2/1"))),
                sourceDocument.getTextElements(), sourceDocument.getTransitions(), sourceDocument.getAutomations());
        var source = saveRevision(synced);
        var request = multiMoveRequest("n05-preserve-relationships", source);
        var actor = mutation().actor();
        var preview = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        var result = batch.commit(request,
                OperationBatchContext.apply(request.batchId(), actor, null, "test", preview.batchDigest()));
        var persisted = saveService.findPayloadDocument(TENANT, result.newRevisionId()).orElseThrow();
        assertEquals(Set.copyOf(synced.getSemanticRelationships()), Set.copyOf(persisted.getSemanticRelationships()));
        assertEquals(synced.getAudioMix(), persisted.getAudioMix());
        assertEquals(source.revisionId(), parentOf(result.newRevisionId()));
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void multiMoveRejectsGroupedClipsBeforeWriting() {
        var original = twoClipDocument();
        var group = GroupRelationship.of(GroupId.of("group-1"),
                List.of(TimelineClipId.of("clip-a"), TimelineClipId.of("clip-b")));
        var grouped = new TimelineDocument(original.getSchemaVersion(), original.getTracks(), original.getMetadata(),
                original.getAudioMix(), List.of(group), List.of(), List.of(), List.of());
        var source = saveRevision(grouped);
        var request = multiMoveRequest("n05-reject-group", source);
        var actor = mutation().actor();
        var preview = assertThrows(BatchException.class,
                () -> batch.preview(request, OperationBatchContext.preview(actor, "test")));
        assertTrue(preview.getMessage().contains("group binding group-1"), preview.getMessage());
        var rejected = assertThrows(BatchException.class, () -> batch.commit(request,
                OperationBatchContext.apply(request.batchId(), actor, null, "test", "0".repeat(64))));
        assertTrue(rejected.getMessage().contains("group binding group-1"), rejected.getMessage());
        assertEquals(source.revisionId(), head());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
    }

    private static OperationBatchRequest multiMoveRequest(String id, TimelineRevision source) {
        var selected = new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("clip-a"), TimelineClipId.of("clip-b")));
        var op = new OperationRequest(OperationDefinition.V1.MOVE.definitionId(), OperationDefinition.V1.MOVE.version(),
                new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT, selected, SelectionSpec.ExpansionPolicy.EXACT),
                new OperationParameters.MoveParameters(time("1/30"), false), source.revisionId(), hash(source), null);
        return new OperationBatchRequest(id, new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                source.revisionId(), List.of(op), null);
    }

    @Test
    void rippleDeletePreservesMovedSidecarEffectsAndRestoresFullSemantics() {
        var first = clip("clip-b", 0, 4);
        var later = clip("clip-a", 6, 10);
        var sourceDocument = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("video-main", "Video", TrackType.VIDEO, List.of(first, later))),
                twoClipDocument().getMetadata());
        var source = saveWithEffects(sourceDocument, null, List.of(blur("z-first", "4"), blur("a-second", "13")));
        var request = rippleRequest("ripple-with-effects", source, "clip-b");
        var actor = mutation().actor();
        var plan = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
        var context = OperationBatchContext.apply(request.batchId(), actor, null, "test", plan.batchDigest());
        var applied = batch.commit(request, context);
        var moved = saveService.findById(TENANT, applied.newRevisionId());
        assertEquals(source.revisionId(), moved.parentRevisionId());
        assertEquals(source.semanticContext().effectReference(), moved.semanticContext().effectReference());
        var snapshot = BatchRevisionFixture.snapshots(dsl).findById(PROJECT, TENANT,
                moved.semanticContext().effectReference().snapshotId()).orElseThrow();
        assertEquals(List.of("z-first", "a-second"), snapshot.entries().stream().map(e -> e.effectInstanceId()).toList());
        assertEquals(List.of("4", "13"), snapshot.entries().stream().map(e -> e.parameters().getFirst().value()).toList());
        var placed = saveService.findPayloadDocument(TENANT, moved.revisionId()).orElseThrow()
                .getTracks().getFirst().clips();
        assertEquals(1, placed.size());
        assertEquals("clip-a", placed.getFirst().getClipId().value());
        assertEquals(time("2/1"), placed.getFirst().getStartTime());
        assertEquals(time("6/1"), placed.getFirst().getEndTime());
        assertEquals(applied.newRevisionId(), batch.commit(request, context).newRevisionId());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        var undo = restoreRequest("undo-ripple-effects", moved, source);
        var restored = saveService.findById(TENANT, applyPrepared(undo).newRevisionId());
        assertEquals(moved.revisionId(), restored.parentRevisionId());
        assertEquals(source.semanticContext(), restored.semanticContext());
        var redo = restoreRequest("redo-ripple-effects", restored, moved);
        var restoredMove = saveService.findById(TENANT, applyPrepared(redo).newRevisionId());
        assertEquals(restored.revisionId(), restoredMove.parentRevisionId());
        assertEquals(moved.semanticContext(), restoredMove.semanticContext());
        assertEquals(4, count("timeline.timeline_revision"));
        System.out.printf("N07_EFFECTS source=%s ripple=%s undo=%s redo=%s effectDigest=%s rows=4%n",
                source.revisionId(), moved.revisionId(), restored.revisionId(), restoredMove.revisionId(),
                snapshot.contentDigest());
    }

    @Test
    void rippleDeleteRejectsRelationshipOnLaterClipAndSeparationOfDeletedEffect() {
        var original = twoClipDocument();
        var foreign = new TimelineTrack("other-video", "Other video", TrackType.VIDEO, List.of(clip("clip-c", 6, 10)));
        var sync = SyncRelationship.of(TimelineClipId.of("clip-b"), time("1/1"),
                TimelineClipId.of("clip-c"), time("1/1"));
        var synced = new TimelineDocument(original.getSchemaVersion(), List.of(original.getTracks().getFirst(), foreign),
                original.getMetadata(), original.getAudioMix(), List.of(sync), List.of(), List.of(), List.of());
        var source = saveRevision(synced);
        assertRippleRejected(rippleRequest("ripple-cross-track-sync", source, "clip-a"), "on clip clip-b");
        var effectSource = revisionWithEffect(source.revisionId(), "4");
        assertRippleRejected(rippleRequest("ripple-deleted-effect", effectSource, "clip-a"), "video-main/clip-a");
    }

    @Test
    void rippleDeleteRollsBackChildHeadCommandAndOutboxAfterInsertFailure() {
        var source = saveRevision(twoClipDocument());
        var request = rippleRequest("ripple-fail-after-insert", source, "clip-a");
        assertRippleRollsBack(source, request);
    }

    @Test
    void rippleInsertRollsBackCopyShiftPinsHeadLedgerAndOutbox() {
        String pin = "a".repeat(64);
        jdbc.update("""
                insert into artifacts.artifact(id,tenant_id,project_id,content_digest,byte_length,
                    media_type,artifact_kind,state,schema_version,created_at)
                values ('insert-source',?,?,?,1024,'VIDEO','SOURCE_MEDIA','AVAILABLE',1,now())
                """, TENANT, PROJECT, pin);
        var original = new TimelineClip("copy-me", "video-stream", "insert-source", pin,
                time("0/1"), time("2/1"), time("0/1"), time("2/1"), "MEDIA_STREAM",
                ConstantRateTemporalMapping.identity());
        var track = new TimelineTrack("video-main", "Video", TrackType.VIDEO, List.of(original, clip("later", 2, 5)));
        var source = saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(track), TimelineMetadata.empty()));
        var def = OperationDefinition.V3.RIPPLE_INSERT;
        var op = new OperationRequest(def.definitionId(), def.version(), new OperationTargetRequest.TimelineTargetRequest(PROJECT),
                new OperationParameters.PasteClipsParameters(track.trackId(), List.of(original.getClipId()),
                        List.of(TimelineClipId.of("copy")), time("2/1")), source.revisionId(), hash(source), null);
        var request = new OperationBatchRequest("failed-ripple-insert", new VersionedAggregateRef("TIMELINE",
                TENANT, PROJECT, PROJECT, "main"), source.revisionId(), List.of(op), null);
        long pins = count("artifacts.artifact_pin");
        assertRippleRollsBack(source, request);
        assertEquals(pins, count("artifacts.artifact_pin"));
    }

    private TimelineRevision rangeFixture(boolean slide) {
        String pin = "a".repeat(64);
        jdbc.update("""
                insert into artifacts.artifact(id,tenant_id,project_id,content_digest,byte_length,
                    media_type,artifact_kind,state,schema_version,created_at)
                values ('slip-source',?,?,?,1024,'VIDEO','SOURCE_MEDIA','AVAILABLE',1,now())
                """, TENANT, PROJECT, pin);
        var clip = new TimelineClip("clip-a", "video-stream", "slip-source", pin, time("5/1"),
                time("8/1"), time("2/1"), time("5/1"), "MEDIA_STREAM", ConstantRateTemporalMapping.identity());
        var clips = new java.util.ArrayList<TimelineClip>();
        clips.add(clip);
        if (slide) {
            clips.add(new TimelineClip("left", "video-stream", "slip-source", pin, time("2/1"),
                    time("5/1"), time("1/1"), time("4/1"), "MEDIA_STREAM", ConstantRateTemporalMapping.identity()));
            clips.add(new TimelineClip("right", "video-stream", "slip-source", pin, time("8/1"),
                    time("12/1"), time("2/1"), time("6/1"), "MEDIA_STREAM", ConstantRateTemporalMapping.identity()));
        }
        var track = new TimelineTrack("video-main", "Video", TrackType.VIDEO, clips);
        return saveWithEffects(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(track),
                TimelineMetadata.empty()), null, List.of(blur("z-first", "4"), blur("a-second", "13")));
    }

    private OperationBatchRequest slipRequest(TimelineRevision base) {
        var def = OperationDefinition.V3.SLIP_CLIP;
        var target = new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("clip-a"))), SelectionSpec.ExpansionPolicy.EXACT);
        var op = new OperationRequest(def.definitionId(), def.version(), target, OperationParameters.SlipParameters.parse("+1"),
                base.revisionId(), hash(base), null);
        return new OperationBatchRequest("slip-one", new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                base.revisionId(), List.of(op), null);
    }

    @Test
    void slipRetainsOrderedBoundEffectsAndRestoresFullSemantics() {
        var base = rangeFixture(false);
        var accepted = saveService.findById(TENANT, applyPrepared(slipRequest(base)).newRevisionId());
        assertEquals(base.revisionId(), accepted.parentRevisionId());
        assertEquals(base.semanticContext().effectReference(), accepted.semanticContext().effectReference());
        var effects = BatchRevisionFixture.snapshots(dsl).findById(PROJECT, TENANT,
                accepted.semanticContext().effectReference().snapshotId()).orElseThrow();
        assertEquals(List.of("z-first", "a-second"), effects.entries().stream().map(e -> e.effectInstanceId()).toList());
        assertEquals(List.of("4", "13"), effects.entries().stream().map(e -> e.parameters().getFirst().value()).toList());
        var clip = saveService.findPayloadDocument(TENANT, accepted.revisionId()).orElseThrow().getTracks().getFirst().clips().getFirst();
        assertEquals(time("3/1"), clip.getTrimStart());
        assertEquals(time("6/1"), clip.getTrimEnd());
        var undone = saveService.findById(TENANT, applyPrepared(restoreRequest("undo-slip", accepted, base)).newRevisionId());
        var redone = saveService.findById(TENANT, applyPrepared(restoreRequest("redo-slip", undone, accepted)).newRevisionId());
        assertEquals(base.semanticContext(), undone.semanticContext());
        assertEquals(accepted.semanticContext(), redone.semanticContext());
    }

    @Test
    void slipRollsBackSourceRangePinsHeadLedgerAndEventsAfterWriteFailure() {
        var source = rangeFixture(false);
        var snapshots = jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id");
        var pins = jdbc.queryForList("select * from artifacts.artifact_pin order by revision_id, artifact_id");
        assertRippleRollsBack(source, slipRequest(source));
        assertEquals(snapshots, jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id"));
        assertEquals(pins, jdbc.queryForList("select * from artifacts.artifact_pin order by revision_id, artifact_id"));
    }

    @Test
    void sharedCutDissolveRollsBackPinsSnapshotsAndLedgerAfterEventFailure() {
        var base = rangeFixture(true);
        var def = OperationDefinition.V3.CREATE_CROSS_DISSOLVE;
        var target = new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("left"))), SelectionSpec.ExpansionPolicy.EXACT);
        var op = new OperationRequest(def.definitionId(), def.version(), target,
                new OperationParameters.TransitionCreateParameters("dissolve", "clip-a", time("1/1")),
                base.revisionId(), hash(base), null);
        var batch = new OperationBatchRequest("dissolve-one", new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                base.revisionId(), List.of(op), null);
        var snapshots = jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id");
        var pins = jdbc.queryForList("select * from artifacts.artifact_pin order by revision_id, artifact_id");
        assertRippleRollsBack(base, batch);
        assertEquals(snapshots, jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id"));
        assertEquals(pins, jdbc.queryForList("select * from artifacts.artifact_pin order by revision_id, artifact_id"));
    }

    @Test
    void subtitleBatchPreservesExactEffectPinAndOriginalEditableText() {
        var base = rangeFixture(false);
        var definition = OperationDefinition.V3.SET_SUBTITLE_CUE;
        var target = new OperationTargetRequest.TimelineTargetRequest(PROJECT);
        String text = "春天来了 🌻\uFE0F\nSpring is here";
        var motion = new com.example.platform.timeline.canonical.SubtitleCueMotion("noto-sc-color-emoji-v1", List.of(
                new com.example.platform.timeline.canonical.SubtitleCueMotion.Key("0",100000,400000,1000000),
                new com.example.platform.timeline.canonical.SubtitleCueMotion.Key("2/1",250000,550000,600000)));
        var parameters = new OperationParameters.SubtitleCueParameters("spring",time("1/1"),time("4/1"),text,200,24,motion);
        var request = new OperationRequest(definition.definitionId(), definition.version(),
                target, parameters, base.revisionId(), hash(base), null);
        var batch = new OperationBatchRequest("subtitle-one", new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                base.revisionId(), List.of(request), null);
        var saved = saveService.findById(TENANT, applyPrepared(batch).newRevisionId());
        assertEquals(base.revisionId(), saved.parentRevisionId());
        assertEquals(base.semanticContext().effectReference(), saved.semanticContext().effectReference());
        var cue = saveService.findPayloadDocument(TENANT, saved.revisionId()).orElseThrow().getTextElements().getFirst();
        assertEquals("spring", cue.id().value());
        assertEquals(text, cue.styledText().content().value());
        assertEquals(motion, cue.subtitleCue());
    }

    @Test
    void subtitlePolicyChangesRejectOldConfirmationButReplayTheOriginalDurableResult() {
        var saved = saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(),
                TimelineMetadata.forSubtitleLanguage("zh-Hans")));
        String sans = "noto-sc-color-emoji-v1";
        String serif = "noto-serif-sc-color-emoji-v1";
        String fixture = "n18-fixture-serif-v1";
        var a = new CanonicalBatchInvocationService(domain, authorization, new SubtitleFontPolicy(
                String.join(",", sans, serif, fixture), sans, "zh-Hans=" + fixture + ",zh-Hant=" + serif));
        var b = new CanonicalBatchInvocationService(domain, authorization, new SubtitleFontPolicy(
                String.join(",", sans, serif), serif, "zh-Hans=" + serif + ",zh-Hant=" + sans));
        var actor = mutation().actor();
        var pc = OperationBatchContext.preview(actor, "font policy");
        var req = subtitleRequest(saved, "policy-default", "default", null, "人月㐀永 🌻");
        var shown = a.preview(req, pc);
        assertEquals(fixture, shown.resolvedSubtitleFont().id());
        assertEquals(sans, a.preview(subtitleRequest(saved, "policy-explicit", "default", sans, "人月㐀永 🌻"), pc)
                .resolvedSubtitleFont().id());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
        var confirm = OperationBatchContext.apply(req.batchId(), actor, null, "font policy", shown.batchDigest());
        assertEquals(BatchErrorCode.PLAN_CHANGED, assertThrows(BatchException.class, () -> b.commit(req, confirm)).code());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));

        var applied = a.commit(req, confirm);
        var replay = b.commit(req, confirm);
        assertTrue(replay.replayed());
        assertEquals(applied.newRevisionId(), replay.newRevisionId());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
        var current = saveService.findById(TENANT, applied.newRevisionId());
        var document = saveService.findPayloadDocument(TENANT, current.revisionId()).orElseThrow();
        assertEquals(fixture, document.getTextElements().getFirst().subtitleCue().fontProfile());
        assertEquals("zh-Hans", document.getMetadata().subtitleTrackLanguage());
        assertEquals(fixture, b.preview(subtitleRequest(current, "policy-edit", "default", null, "Changed"), pc)
                .resolvedSubtitleFont().id());
        assertEquals(serif, b.preview(subtitleRequest(current, "policy-new", "new", null, "New"), pc)
                .resolvedSubtitleFont().id());
        assertThrows(IllegalArgumentException.class, () ->
                b.preview(subtitleRequest(current, "retired", "new", fixture, "New"), pc));
        var changedBody = subtitleRequest(saved, "policy-default", "default", null, "Different");
        assertEquals(BatchErrorCode.PLAN_CHANGED, assertThrows(BatchException.class,
                () -> b.commit(changedBody, confirm)).code());
        assertEquals(2, count("timeline.timeline_revision"));
    }

    @Test
    void unchangedSubtitleReplaysItsBaseWithoutInventingANewRevision() {
        var base = saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(),
                TimelineMetadata.forSubtitleLanguage("zh-Hans")));
        String old = "noto-sc-color-emoji-v1", next = "noto-serif-sc-color-emoji-v1";
        var initial = applyPrepared(subtitleRequest(base, "seed-noop", "cue", old, "Keep"));
        var current = saveService.findById(TENANT, initial.newRevisionId());
        var previous = new CanonicalBatchInvocationService(domain, authorization,
                new SubtitleFontPolicy(old + "," + next, old, "zh-Hans=" + old));
        var changedPolicy = new CanonicalBatchInvocationService(domain, authorization,
                new SubtitleFontPolicy(next, next, "zh-Hans=" + next));
        var request = subtitleRequest(current, "unchanged-cue", "cue", null, "Keep");
        var actor = mutation().actor();
        var preview = previous.preview(request, OperationBatchContext.preview(actor, "unchanged"));
        assertTrue(preview.noOp());
        var confirmation = OperationBatchContext.apply(request.batchId(), actor, null, "unchanged", preview.batchDigest());
        var first = previous.commit(request, confirmation);
        assertEquals(BatchCommitResult.NO_OP, first.status());
        assertFalse(first.replayed());
        assertNull(first.newRevisionId());
        var repeated = changedPolicy.commit(request, confirmation);
        assertTrue(repeated.replayed());
        assertEquals(BatchCommitResult.NO_OP, repeated.status());
        assertNull(repeated.newRevisionId());
        assertEquals(current.revisionId(), repeated.baseRevisionId());
        assertEquals(hash(current), repeated.newContentHash());
        assertEquals(repeated, changedPolicy.replayCompleted(request, confirmation));
        var altered = subtitleRequest(current, request.batchId(), "cue", null, "Changed");
        assertEquals(BatchErrorCode.PLAN_CHANGED, assertThrows(BatchException.class,
                () -> changedPolicy.commit(altered, confirmation)).code());
        var other = OperationBatchContext.apply(request.batchId(),
                CanonicalActor.user("other-editor", TENANT, Set.of("EDITOR"), "test"), null,
                "unchanged", preview.batchDigest());
        assertEquals(BatchErrorCode.COMMAND_ID_CONFLICT, assertThrows(BatchException.class,
                () -> changedPolicy.commit(request, other)).code());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(2, count("timeline.apply_command"));
        assertEquals(1, jdbc.queryForObject("""
                select count(*) from timeline.apply_command where apply_command_id = ?
                  and result_revision_id is null and result_status = 'NO_OP'
                """, Integer.class, request.batchId()));
    }

    @Test
    void existingSubtitleCommandFromBeforeTheCatalogReplaysWithoutResolvingTheNewDefault() {
        String sans = "noto-sc-color-emoji-v1", serif = "noto-serif-sc-color-emoji-v1";
        var base = saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(), TimelineMetadata.empty()));
        var wire = subtitleRequest(base, "pre-policy-omitted", "old", null, "Legacy command");
        var original = wire.operations().getFirst();
        var legacy = ((OperationParameters.SubtitleCueParameters) original.parameters()).withResolvedFont(sans).asLegacyReceipt();
        var step = new OperationRequest(original.definitionId(), original.version(), original.target(),
                legacy, original.baseRevisionId(), original.baseContentHash(), null);
        var old = new OperationBatchRequest(wire.batchId(), wire.target(), base.revisionId(), List.of(step), null);
        var planned = new com.example.platform.operation.batch.OperationBatchPlanner().plan(old, domain);
        var actor = mutation().actor();
        var bound = com.example.platform.operation.plan.AuthorizationDecision.allow(planned.batchDigest(),
                actor.actorId(), PROJECT, TENANT, "main", "legacy-fixture");
        var confirm = OperationBatchContext.apply(old.batchId(), actor, null, "legacy-fixture", planned.batchDigest());
        var committed = domain.commit(old, planned,
                OperationBatchContext.apply(old.batchId(), actor, bound, "legacy-fixture", planned.batchDigest()));
        var newPolicy = new CanonicalBatchInvocationService(domain, authorization,
                new SubtitleFontPolicy(sans + "," + serif, serif, ""));
        var replay = newPolicy.commit(wire, confirm);
        assertTrue(replay.replayed());
        assertEquals(committed.newRevisionId(), replay.newRevisionId());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void completedFadeOmissionFromBeforeF1ReplaysWithoutASecondRevision() {
        String sans = "noto-sc-color-emoji-v1";
        var base = saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(), TimelineMetadata.empty()));
        var seed = subtitleRequest(base, "fade-seed", "cue", sans, "FadeWord");
        var fade = new com.example.platform.timeline.canonical.SubtitleCueMotion.SelectedTextFade(0, 8, "0", "1/1");
        var motion = new com.example.platform.timeline.canonical.SubtitleCueMotion(sans, List.of(), List.of(), fade);
        var seeded = applyPrepared(withCueParameters(seed,
                new OperationParameters.SubtitleCueParameters("cue", time("0"), time("2/1"), "FadeWord", 240, 24, motion)));
        var head = saveService.findById(TENANT, seeded.newRevisionId());

        // Freeze the plan that the reviewed N20 candidate would have committed when the field was omitted.
        var wire = subtitleRequest(head, "old-fade-omission", "cue", sans, "FadeWord");
        var legacy = ((OperationParameters.SubtitleCueParameters) wire.operations().getFirst().parameters()).asCompletedFadeOmission();
        var old = withCueParameters(wire, legacy);
        var plan = new com.example.platform.operation.batch.OperationBatchPlanner().plan(old, domain);
        var actor = mutation().actor();
        var bound = com.example.platform.operation.plan.AuthorizationDecision.allow(plan.batchDigest(),
                actor.actorId(), PROJECT, TENANT, "main", "pre-f1-fixture");
        var accepted = domain.commit(old, plan,
                OperationBatchContext.apply(old.batchId(), actor, bound, "pre-f1-fixture", plan.batchDigest()));

        var invocation = new CanonicalBatchInvocationService(domain, authorization);
        var replay = invocation.commit(wire,
                OperationBatchContext.apply(wire.batchId(), actor, null, "pre-f1-fixture", plan.batchDigest()));
        assertTrue(replay.replayed());
        assertEquals(accepted.newRevisionId(), replay.newRevisionId());
        assertNull(saveService.findPayloadDocument(TENANT, replay.newRevisionId()).orElseThrow()
                .getTextElements().getFirst().subtitleCue().selectedTextFade());
        assertEquals(3, count("timeline.timeline_revision"));
        assertEquals(2, count("timeline.apply_command"));
    }

    private static OperationBatchRequest withCueParameters(OperationBatchRequest batch, OperationParameters.SubtitleCueParameters parameters) {
        var source = batch.operations().getFirst();
        var step = new OperationRequest(source.definitionId(), source.version(), source.target(),
                parameters, source.baseRevisionId(), source.baseContentHash(), source.requestMetadata());
        return new OperationBatchRequest(batch.batchId(), batch.target(), batch.baseRevisionId(), List.of(step), batch.message());
    }

    @Test
    void historicalMissingFontRetainsSansWhenLaterDefaultIsSerif() {
        String sans = "noto-sc-color-emoji-v1";
        String serif = "noto-serif-sc-color-emoji-v1";
        var actor = mutation().actor();
        var pc = OperationBatchContext.preview(actor, "old font");
        var base = saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(), TimelineMetadata.empty()));
        var initial = applyPrepared(subtitleRequest(base, "font-fixture", "old", sans, "Legacy"));
        var doc = saveService.findPayloadDocument(TENANT, initial.newRevisionId()).orElseThrow();
        var cue = doc.getTextElements().getFirst();
        var legacy = new com.example.platform.timeline.canonical.TextElement(cue.id(), cue.start(), cue.duration(),
                cue.styledText(), cue.frame(), cue.fallbackPolicy(), cue.resolvedFontRuns(),
                new com.example.platform.timeline.canonical.SubtitleCueMotion(null, cue.subtitleCue().keys()));
        var oldDoc = new TimelineDocument(doc.getSchemaVersion(), doc.getTracks(), doc.getMetadata(),
                doc.getAudioMix(), doc.getSemanticRelationships(), List.of(legacy), doc.getTransitions(), doc.getAutomations());
        var old = saveService.saveRevision(mutation(), initial.newRevisionId(), oldDoc);
        var loaded = saveService.findRestoreSource(PROJECT, TENANT, old.revisionId()).orElseThrow().document();
        assertNull(loaded.getTextElements().getFirst().subtitleCue().fontProfile());
        var newPolicy = new CanonicalBatchInvocationService(domain, authorization,
                new SubtitleFontPolicy(sans + "," + serif, serif, ""));
        assertEquals(sans, newPolicy.preview(subtitleRequest(old, "legacy-edit", "old", null, "Editing another property"), pc)
                .resolvedSubtitleFont().id());
        assertEquals(serif, newPolicy.preview(subtitleRequest(old, "global-new", "fresh", null, "Global"), pc)
                .resolvedSubtitleFont().id());
    }

    @Test
    void inlinePinsSurviveCatalogWithdrawalAndExactReplay() {
        var base = saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(), TimelineMetadata.empty()));
        String sans = "noto-sc-color-emoji-v1";
        String other = "n18-fixture-serif-v1";
        var enabled = new CanonicalBatchInvocationService(domain, authorization, new SubtitleFontPolicy(sans + "," + other, sans, ""));
        var withdrawn = new CanonicalBatchInvocationService(domain, authorization, new SubtitleFontPolicy(sans, sans, ""));
        var run = new com.example.platform.fonttext.typography.SubtitleFontRun(1, 4, other);
        var request = subtitleRequest(base, "inline-command", "cue", sans, "中ABC🌻", List.of(run));
        var actor = mutation().actor();
        var preview = OperationBatchContext.preview(actor, "inline font");
        var plan = enabled.preview(request, preview);
        var apply = OperationBatchContext.apply(request.batchId(), actor, null, "inline font", plan.batchDigest());
        assertThrows(IllegalArgumentException.class, () -> withdrawn.preview(request, preview));
        assertEquals(BatchErrorCode.PLAN_CHANGED, assertThrows(BatchException.class, () -> withdrawn.commit(request, apply)).code());
        var accepted = enabled.commit(request, apply);
        assertEquals(accepted.newRevisionId(), withdrawn.commit(request, apply).newRevisionId());
        var head = saveService.findById(TENANT, accepted.newRevisionId());
        var cue = saveService.findPayloadDocument(TENANT, head.revisionId()).orElseThrow().getTextElements().getFirst();
        assertEquals(List.of(run), cue.subtitleCue().fontRuns());
        assertEquals(3, cue.styledText().styleRuns().size());
        assertNotNull(withdrawn.preview(subtitleRequest(head, "keep", "cue", sans, "中ABC🌻尾", List.of(run)), preview));
        assertThrows(IllegalArgumentException.class, () ->
                withdrawn.preview(subtitleRequest(head, "replace", "cue", sans, "中DEF🌻", List.of(run)), preview));
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    private OperationBatchRequest subtitleRequest(TimelineRevision base, String batchId, String cueId, String profile, String text) {
        return subtitleRequest(base, batchId, cueId, profile, text, List.of());
    }

    @Test
    void reviewedNamedSubtitleUndoAndRedoRestoreThePinnedCue() {
        var main = seedCanonicalTrackedSubtitle(false);
        var original = loadCue(main.revisionId());
        saveService.createEditingRef(mutation(), "alternate", main.revisionId(), "reviewed-caption").orElseThrow();
        var edit = reviewed(namedCue(main, "reviewed-text", "cue", "SAFE PORTER", original.subtitleCue(), "alternate"));
        var changed = saveService.findById(TENANT, applyPrepared(edit).newRevisionId());
        assertEquals("SAFE PORTER", loadCue(changed.revisionId()).styledText().content().value());
        var undo = applyPrepared(restoreRequest("undo-reviewed-text", changed, main, "alternate"));
        assertEquals(original, loadCue(undo.newRevisionId()));
        var undone = saveService.findById(TENANT, undo.newRevisionId());
        var redo = applyPrepared(restoreRequest("redo-reviewed-text", undone, changed, "alternate"));
        assertEquals(loadCue(changed.revisionId()), loadCue(redo.newRevisionId()));
        assertEquals(main.revisionId(), refHead("main"));
    }

    @Test
    void namedSubtitlePreservesCompleteTrackingAcrossApplyUndoRedoAndIdenticalReplay() {
        var main = seedCanonicalTrackedSubtitle(false);
        var original = loadCue(main.revisionId());
        saveService.createEditingRef(mutation(), "alternate", main.revisionId(), "tracked-fork").orElseThrow();
        var body = namedCue(main, "port", "cue", "SAFE PORTER", original.subtitleCue(), "alternate");
        long rows = count("timeline.timeline_revision");
        long commands = count("timeline.apply_command");
        var actor = mutation().actor();
        var plan = batch.preview(body, OperationBatchContext.preview(actor, "test"));
        assertEquals(main.revisionId(), refHead("alternate"));
        assertEquals(rows, count("timeline.timeline_revision"));
        assertEquals(commands, count("timeline.apply_command"));
        var applied = batch.commit(body, OperationBatchContext.apply(body.batchId(), actor, null, "test", plan.batchDigest()));
        var changed = saveService.findById(TENANT, applied.newRevisionId());
        assertEquals("SAFE PORTER", loadCue(changed.revisionId()).styledText().content().value());
        assertEquals(original.styledText().styleRuns(), loadCue(changed.revisionId()).styledText().styleRuns());
        var undo = applyPrepared(restoreRequest("tracked-undo", changed, main, "alternate"));
        assertEquals(original, loadCue(undo.newRevisionId()));
        var undone = saveService.findById(TENANT, undo.newRevisionId());
        var redo = applyPrepared(restoreRequest("tracked-redo", undone, changed, "alternate"));
        assertEquals(loadCue(changed.revisionId()), loadCue(redo.newRevisionId()));
        assertEquals(main.revisionId(), refHead("main"));
        assertEquals(rows + 3, count("timeline.timeline_revision"));
        assertEquals(commands + 3, count("timeline.apply_command"));
        var head = saveService.findById(TENANT, redo.newRevisionId());
        var same = namedCue(head, "tracked-same", "cue", "SAFE PORTER", original.subtitleCue(), "alternate");
        assertTrue(batch.preview(same, OperationBatchContext.preview(actor, "test")).noOp());
        assertEquals(BatchCommitResult.NO_OP, applyPrepared(same).status());
        assertTrue(applyPrepared(same).replayed());
        assertEquals(main.revisionId(), refHead("main"));
        assertEquals(head.revisionId(), refHead("alternate"));
        assertEquals(rows + 3, count("timeline.timeline_revision"));
        assertEquals(commands + 4, count("timeline.apply_command"));
        assertEquals(original.styledText().styleRuns(), loadCue(head.revisionId()).styledText().styleRuns());
    }

    @Test
    void namedSubtitleRejectsAmbiguousCanonicalStylesWithoutAdvancingEitherHead() {
        var main = seedCanonicalTrackedSubtitle(true);
        saveService.createEditingRef(mutation(), "alternate", main.revisionId(), "ambiguous-fork").orElseThrow();
        var op = namedCue(main, "cross-style", "cue", "SAFE PORTER", loadCue(main.revisionId()).subtitleCue(), "alternate");
        long rows = count("timeline.timeline_revision");
        long commands = count("timeline.apply_command");
        var actor = mutation().actor();
        var preview = assertThrows(BatchException.class, () -> batch.preview(op, OperationBatchContext.preview(actor, "test")));
        assertEquals(BatchErrorCode.STEP_PLAN_FAILED, preview.code());
        assertTrue(preview.getMessage().contains("canonical text style"));
        assertEquals(BatchErrorCode.STEP_PLAN_FAILED, assertThrows(BatchException.class, () ->
            batch.commit(op, OperationBatchContext.apply(op.batchId(), actor, null, "test", "0".repeat(64)))).code());
        assertEquals(main.revisionId(), refHead("main"));
        assertEquals(main.revisionId(), refHead("alternate"));
        assertEquals(rows, count("timeline.timeline_revision"));
        assertEquals(commands, count("timeline.apply_command"));
    }

    private TimelineRevision seedCanonicalTrackedSubtitle(boolean split) {
        var base = saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(), TimelineMetadata.empty()));
        var ordinary = applyPrepared(subtitleRequest(base, "tracked-seed", "cue", null, "SAFE HARBOR"));
        var doc = saveService.findPayloadDocument(TENANT, ordinary.newRevisionId()).orElseThrow();
        var cue = doc.getTextElements().getFirst();
        var source = cue.styledText().styleRuns().getFirst().style();
        var style = new com.example.platform.fonttext.typography.TextStyle(source.fontSelection(), source.fontSize(),
                com.example.platform.fonttext.typography.FontRational.of(3, 2), source.features());
        var other = new com.example.platform.fonttext.typography.TextStyle(source.fontSelection(), source.fontSize(),
                com.example.platform.fonttext.typography.FontRational.whole(2), source.features());
        var runs = new java.util.ArrayList<com.example.platform.fonttext.typography.TextStyleRun>();
        runs.add(new com.example.platform.fonttext.typography.TextStyleRun(
                com.example.platform.fonttext.text.TextRange.of(0, split ? 7 : 11), style));
        if (split) runs.add(new com.example.platform.fonttext.typography.TextStyleRun(
                com.example.platform.fonttext.text.TextRange.of(7, 11), other));
        var styled = new com.example.platform.fonttext.text.StyledText(cue.styledText().content(),
                cue.styledText().semanticRuns(), runs, cue.styledText().paragraphStyle());
        var seeded = new com.example.platform.timeline.canonical.TextElement(cue.id(), cue.start(), cue.duration(),
                styled, cue.frame(), cue.fallbackPolicy(), cue.resolvedFontRuns(), cue.subtitleCue());
        var updated = new TimelineDocument(doc.getSchemaVersion(), doc.getTracks(), doc.getMetadata(), doc.getAudioMix(),
                doc.getSemanticRelationships(), List.of(seeded), doc.getTransitions(), doc.getAutomations());
        return saveService.saveRevision(mutation(), ordinary.newRevisionId(), updated);
    }

    private com.example.platform.timeline.canonical.TextElement loadCue(String revision) {
        return saveService.findPayloadDocument(TENANT, revision).orElseThrow().getTextElements().getFirst();
    }

    @Test
    void namedSubtitleTextUndoRedoPreservesVoiceoverCueStyleAndControlCue() {
        var base = saveVoiceoverFork();
        var serif = "noto-serif-sc-color-emoji-v1";
        var decorations = new com.example.platform.timeline.canonical.SubtitleCueMotion.Decoration(
                "sunflower-v1", "right-of-cue-v1", true, "0", "2/1");
        var keys = List.of(new com.example.platform.timeline.canonical.SubtitleCueMotion.Key("0", 100000, 550000, 1000000),
                new com.example.platform.timeline.canonical.SubtitleCueMotion.Key("1/1", 150000, 550000, 900000));
        var styled = new com.example.platform.timeline.canonical.SubtitleCueMotion(serif, keys, List.of(), null, decorations);
        var original = saveService.findById(TENANT, applyPrepared(namedCue(base, "target", "cue", "Safe harbor", styled, "main")).newRevisionId());
        var main = saveService.findById(TENANT, applyPrepared(subtitleRequest(original, "control", "control", serif, "Control")).newRevisionId());
        var alt = new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "alternate");
        saveService.createEditingRef(mutation(), alt.refId(), main.revisionId(), "subtitle-fork").orElseThrow();
        var voice = saveService.findById(TENANT, applyPrepared(voiceover(alt, main, "voice-then-subtitle", "1/1")).newRevisionId());
        var request = namedCue(voice, "translate", "cue", "Puerto seguro", styled, alt.refId());
        var result = applyPrepared(request);
        assertTrue(applyPrepared(request).replayed());
        var translated = saveService.findById(TENANT, result.newRevisionId());
        var from = saveService.findPayloadDocument(TENANT, voice.revisionId()).orElseThrow();
        var to = saveService.findPayloadDocument(TENANT, translated.revisionId()).orElseThrow();
        var beforeCue = from.getTextElements().stream().filter(e -> e.id().value().equals("cue")).findFirst().orElseThrow();
        var afterCue = to.getTextElements().stream().filter(e -> e.id().value().equals("cue")).findFirst().orElseThrow();
        assertEquals("Puerto seguro", afterCue.styledText().content().value());
        assertEquals(beforeCue.subtitleCue(), afterCue.subtitleCue());
        assertEquals(beforeCue.frame(), afterCue.frame());
        assertEquals(from.getTextElements().stream().filter(e -> e.id().value().equals("control")).toList(),
                to.getTextElements().stream().filter(e -> e.id().value().equals("control")).toList());
        assertEquals("f1-replacement", to.getTracks().getFirst().clips().getFirst().getArtifactId());
        assertEquals(hash(voice), applyPrepared(restoreRequest("undo-subtitle", translated, voice, alt.refId())).newContentHash());
        var undone = saveService.findById(TENANT, refHead(alt.refId()));
        assertEquals(hash(translated), applyPrepared(restoreRequest("redo-subtitle", undone, translated, alt.refId())).newContentHash());
        assertEquals(main.revisionId(), refHead("main"));
    }

    @Test
    void namedSubtitleRejectsBroaderCueEditsButShiftsUnchangedInlineAndFadeRanges() {
        var base = saveVoiceoverFork();
        var serif = "noto-serif-sc-color-emoji-v1";
        var sans = "noto-sc-color-emoji-v1";
        var old = new com.example.platform.timeline.canonical.SubtitleCueMotion(sans, List.of(),
                List.of(new com.example.platform.fonttext.typography.SubtitleFontRun(4, 8, serif)),
                new com.example.platform.timeline.canonical.SubtitleCueMotion.SelectedTextFade(4, 8, "0", "1/2"));
        var main = saveService.findById(TENANT, applyPrepared(namedCue(base, "seed-styled", "cue", "OLD KEEP", old, "main")).newRevisionId());
        saveService.createEditingRef(mutation(), "alternate", main.revisionId(), "styled-fork").orElseThrow();
        var alternate = "alternate";
        var gap = new com.example.platform.timeline.canonical.SubtitleCueMotion(sans, List.of());
        rejectVoiceoverRestore(namedCue(main, "new-cue", "another", "Unrelated", gap, alternate), main, main);
        rejectVoiceoverRestore(namedCue(main, "break-style", "cue", "NEW WORD", gap, alternate), main, main);
        rejectVoiceoverRestore(namedCue(main, "change-font", "cue", "NEW KEEP",
                new com.example.platform.timeline.canonical.SubtitleCueMotion(serif, List.of(), old.fontRuns(), old.selectedTextFade()), alternate),
                main, main);
        var raw = namedCue(main, "retime", "cue", "NEW KEEP", old, alternate);
        var retime = new OperationParameters.SubtitleCueParameters("cue", time("0"), time("3/1"), "NEW KEEP", 160, 24, old);
        rejectVoiceoverRestore(withCueParameters(raw, retime), main, main);
        var remove = OperationDefinition.V3.REMOVE_SUBTITLE_CUE;
        rejectVoiceoverRestore(new OperationBatchRequest("remove-cue", raw.target(), main.revisionId(),
                List.of(new OperationRequest(remove.definitionId(), remove.version(), new OperationTargetRequest.TimelineTargetRequest(PROJECT),
                        new OperationParameters.RemoveSubtitleCueParameters("cue"), main.revisionId(), hash(main), null)), null), main, main);
        var shifted = new com.example.platform.timeline.canonical.SubtitleCueMotion(sans, List.of(),
                List.of(new com.example.platform.fonttext.typography.SubtitleFontRun(7, 11, serif)),
                new com.example.platform.timeline.canonical.SubtitleCueMotion.SelectedTextFade(7, 11, "0", "1/2"));
        var changed = applyPrepared(namedCue(main, "keep-style", "cue", "LONGER KEEP", shifted, alternate));
        var cue = saveService.findPayloadDocument(TENANT, changed.newRevisionId()).orElseThrow().getTextElements().getFirst();
        assertEquals(shifted, cue.subtitleCue());
        assertEquals(main.revisionId(), refHead("main"));
    }

    private OperationBatchRequest namedCue(TimelineRevision base, String command, String cueId, String text,
            com.example.platform.timeline.canonical.SubtitleCueMotion motion, String ref) {
        var def = OperationDefinition.V3.SET_SUBTITLE_CUE;
        var params = new OperationParameters.SubtitleCueParameters(cueId, time("0"), time("2/1"), text, 160, 24,
                motion, motion.fontProfile() == null);
        return new OperationBatchRequest(command, new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, ref),
                base.revisionId(), List.of(new OperationRequest(def.definitionId(), def.version(),
                        new OperationTargetRequest.TimelineTargetRequest(PROJECT), params, base.revisionId(), hash(base), null)), null);
    }

    private OperationBatchRequest subtitleRequest(TimelineRevision base, String batchId, String cueId,
            String profile, String text, List<com.example.platform.fonttext.typography.SubtitleFontRun> runs) {
        var def = OperationDefinition.V3.SET_SUBTITLE_CUE;
        var params = new OperationParameters.SubtitleCueParameters(cueId, time("0"), time("2/1"), text, 160, 24,
                new com.example.platform.timeline.canonical.SubtitleCueMotion(profile, List.of(), runs), profile == null);
        var request = new OperationRequest(def.definitionId(), def.version(), new OperationTargetRequest.TimelineTargetRequest(PROJECT),
                params, base.revisionId(), hash(base), null);
        return new OperationBatchRequest(batchId, new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                base.revisionId(), List.of(request), null);
    }

    private OperationBatchRequest positionRequest(TimelineRevision base, String batchId, String samples) {
        var def = OperationDefinition.V3.SET_POSITION_KEYS;
        var target = new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("clip-a"))), SelectionSpec.ExpansionPolicy.EXACT);
        var keys = samples.isEmpty() ? new com.example.platform.timeline.semantics.effect.PositionKeys(List.of())
                : com.example.platform.timeline.semantics.effect.PositionKeys.parseSamples(samples);
        var op = new OperationRequest(def.definitionId(), def.version(), target, new OperationParameters.PositionParameters(keys),
                base.revisionId(), hash(base), null);
        return new OperationBatchRequest(batchId, new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                base.revisionId(), List.of(op), null);
    }

    @Test
    void movingEarlierOnTheSameAndAnotherTrackKeepsTheMixedPictureClocksAfterReopen() {
        var picture = clip("clip-a", 5, 8);
        var position = PositionKeys.parseSamples("6/1;100000;-80000|7/1;250000;50000");
        var rotation = new PictureChannel(PictureChannel.Property.ROTATION, List.of(
                new PictureChannel.Key(time("7/90"), 12000000, IntervalEasing.LINEAR)))
                .bind("clip-a", null, picture.getStartTime());
        var curves = List.of(position.curve("clip-a", true, null), position.curve("clip-a", false, null), rotation);
        var expected = PictureAnimation.forClip(curves, picture).orElseThrow();
        var initial = saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(
                new TimelineTrack("video-main", "Video", TrackType.VIDEO, List.of(picture)),
                new TimelineTrack("video-b", "Other", TrackType.VIDEO, List.of())),
                TimelineMetadata.empty(), AudioMix.EMPTY, List.of(), List.of(), List.of(), curves));
        var move = commit("move-back", initial, moveAbsolute(initial, "clip-a", 3), null);
        var first = saveService.findById(TENANT, move.newRevisionId());
        var relocate = clipRequest(OperationDefinition.V3.RELOCATE_CLIP, first, "clip-a",
                new OperationParameters.RelocateClipParameters(time("1/2"), true, "video-b"));
        var second = commit("relocate-back", first, relocate, null);
        assertTrue(commit("relocate-back", first, relocate, null).replayed());
        for (var result : List.of(move, second)) {
            boolean relocated = result == second;
            var saved = saveService.findPayloadDocument(TENANT, result.newRevisionId()).orElseThrow();
            var owner = saved.getTracks().stream().filter(track -> !track.clips().isEmpty()).findFirst().orElseThrow();
            assertEquals(relocated ? "video-b" : "video-main", owner.trackId());
            var moved = owner.clips().getFirst();
            assertEquals(time(relocated ? "1/2" : "3/1"), moved.getStartTime());
            assertEquals(expected, PictureAnimation.forClip(saved.getAutomations(), moved).orElseThrow());
            assertTrue(saved.getAutomations().contains(rotation));
            assertEquals(2, saved.getAutomations().stream().filter(PositionKeys::isPosition).count());
        }
    }

    @Test
    void pairedPositionKeysRollBackAtomicallyAfterOutboxFailure() {
        var base = rangeFixture(false);
        var batch = positionRequest(base, "position-one", "6/1;100000;-80000|7/1;250000;50000");
        var snapshots = jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id");
        var pins = jdbc.queryForList("select * from artifacts.artifact_pin order by revision_id, artifact_id");
        assertRippleRollsBack(base, batch);
        assertEquals(snapshots, jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id"));
        assertEquals(pins, jdbc.queryForList("select * from artifacts.artifact_pin order by revision_id, artifact_id"));
    }

    @Test
    void positionAndClearKeepTheExactSeparatelyStoredEffectCommitment() {
        var base = rangeFixture(false);
        var first = applyPrepared(positionRequest(base, "position-set", "6/1;100000;-80000|7/1;250000;50000"));
        var saved = saveService.findById(TENANT, first.newRevisionId());
        assertEquals(base.semanticContext().effectReference(), saved.semanticContext().effectReference());
        assertEquals(base.revisionId(), saved.parentRevisionId());
        var cleared = saveService.findById(TENANT, applyPrepared(positionRequest(saved, "position-clear", "")).newRevisionId());
        assertEquals(saved.revisionId(), cleared.parentRevisionId());
        assertEquals(base.semanticContext(), cleared.semanticContext());
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var baseline = json.valueToTree(saveService.findPayloadDocument(TENANT, base.revisionId()).orElseThrow());
        var savedDocument = json.valueToTree(saveService.findPayloadDocument(TENANT, saved.revisionId()).orElseThrow());
        var clearedDocument = json.valueToTree(saveService.findPayloadDocument(TENANT, cleared.revisionId()).orElseThrow());
        assertEquals(baseline.path("tracks"), savedDocument.path("tracks"));
        assertEquals(baseline, clearedDocument);
    }

    private OperationBatchRequest scaleRequest(TimelineRevision base, String batchId, String samples) {
        var def = OperationDefinition.V3.SET_SCALE_KEYS;
        var target = new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("clip-a"))), SelectionSpec.ExpansionPolicy.EXACT);
        var keys = samples.isEmpty() ? new com.example.platform.timeline.semantics.effect.ScaleKeys(List.of())
                : com.example.platform.timeline.semantics.effect.ScaleKeys.parseSamples(samples);
        var op = new OperationRequest(def.definitionId(), def.version(), target, new OperationParameters.ScaleParameters(keys),
                base.revisionId(), hash(base), null);
        return new OperationBatchRequest(batchId, new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                base.revisionId(), List.of(op), null);
    }

    @Test
    void scaleKeysAndClearPreserveStaticTransformPositionAndSeparateEffects() {
        var base = rangeFixture(false);
        var withPosition = saveService.findById(TENANT, applyPrepared(positionRequest(base, "scale-existing-position",
                "6/1;100000;-80000|7/1;250000;50000")).newRevisionId());
        var set = scaleRequest(withPosition, "scale-set", "6/1;1000000|13/2;1500000|7/1;1000000");
        var animated = saveService.findById(TENANT, applyPrepared(set).newRevisionId());
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var before = json.valueToTree(saveService.findPayloadDocument(TENANT, withPosition.revisionId()).orElseThrow());
        var after = json.valueToTree(saveService.findPayloadDocument(TENANT, animated.revisionId()).orElseThrow());
        assertEquals(withPosition.revisionId(), animated.parentRevisionId());
        assertEquals(withPosition.semanticContext().effectReference(), animated.semanticContext().effectReference());
        assertEquals(before.path("tracks"), after.path("tracks"));
        assertEquals(3, after.path("automations").size());
        var cleared = saveService.findById(TENANT, applyPrepared(scaleRequest(animated, "scale-clear", "")).newRevisionId());
        assertEquals(animated.revisionId(), cleared.parentRevisionId());
        assertEquals(withPosition.semanticContext(), cleared.semanticContext());
        assertEquals(before, json.valueToTree(saveService.findPayloadDocument(TENANT, cleared.revisionId()).orElseThrow()));
    }

    @Test
    void scaleKeysRollBackAtomicallyAfterOutboxFailure() {
        var base = rangeFixture(false);
        assertRippleRollsBack(base, scaleRequest(base, "scale-rolls-back", "6/1;1000000|7/1;1250000"));
    }

    @Test
    void audioGainCurvePreservesStaticRouteInOneRevision() {
        var doc = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("audio-main", "Audio", TrackType.AUDIO, List.of(clip("clip-a", 1, 5, true)))),
                new TimelineMetadata("gain", "exact-v1", Map.of()));
        var base = saveRevision(doc);
        var def = OperationDefinition.V3.SET_GAIN_KEYS;
        var target = new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("clip-a"))),
                SelectionSpec.ExpansionPolicy.EXACT);
        var curve = com.example.platform.timeline.semantics.effect.GainKeys.parseSamples(
                "3/2;1000000|7/3;250000|9/2;0");
        var op = new OperationRequest(def.definitionId(), def.version(), target,
                new OperationParameters.GainParameters(curve), base.revisionId(), hash(base), null);
        var batch = new OperationBatchRequest("gain-curve-test",
                new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"), base.revisionId(), List.of(op), null);
        var result = applyPrepared(batch);
        var animated = saveService.findById(TENANT, result.newRevisionId());
        assertEquals(base.revisionId(), animated.parentRevisionId());
        assertEquals(curve.curve("clip-a", null), saveService.findPayloadDocument(TENANT, result.newRevisionId())
                .orElseThrow().getAutomations().getFirst());
        assertEquals(doc.getAudioMix(), saveService.findPayloadDocument(TENANT, result.newRevisionId()).orElseThrow().getAudioMix());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));
    }

    @Test
    void fadeConfirmationPreservesManualKeysAndReplaysWithoutAnotherRevision() {
        var manual = com.example.platform.timeline.semantics.effect.GainKeys.parseSamples(
                "3/2;500000|2/1;1000000").curve("clip-a", null);
        String pin = "a".repeat(64);
        jdbc.update("""
                insert into artifacts.artifact(id,tenant_id,project_id,content_digest,byte_length,
                    media_type,artifact_kind,state,schema_version,created_at)
                values ('audio-fade-source',?,?,?,1024,'AUDIO','SOURCE_MEDIA','AVAILABLE',1,now())
                """, TENANT, PROJECT, pin);
        var pinned = new TimelineClip("clip-a", "audio-stream", "audio-fade-source", pin,
                time("1/1"), time("5/1"), MediaTime.ZERO, time("4/1"), "MEDIA_STREAM",
                ConstantRateTemporalMapping.identity());
        var doc = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("audio-main", "Audio", TrackType.AUDIO, List.of(pinned))),
                new TimelineMetadata("fades", "exact", Map.of()), null, List.of(), List.of(), List.of(), List.of(manual));
        var base = saveRevision(doc);
        var request = fadeRequest(base, "fade-both", time("1/1"), time("1/2"));
        var actor = mutation().actor();
        var preview = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(0, count("timeline.apply_command"));
        var apply = OperationBatchContext.apply(request.batchId(), actor, null, "test", preview.batchDigest());
        var accepted = batch.commit(request, apply);
        assertEquals(accepted.newRevisionId(), batch.commit(request, apply).newRevisionId());
        assertEquals(2, count("timeline.timeline_revision"));
        assertEquals(1, count("timeline.apply_command"));

        var saved = saveService.findById(TENANT, accepted.newRevisionId());
        assertEquals(base.revisionId(), saved.parentRevisionId());
        var persisted = saveService.findPayloadDocument(TENANT, saved.revisionId()).orElseThrow();
        assertEquals(List.of(manual), persisted.getAutomations());
        assertEquals(doc.getAudioMix(), persisted.getAudioMix());
        assertEquals(List.of("1/1", "1/2"), persisted.getTracks().getFirst().clips().getFirst().getEffects()
                .stream().map(e -> e.parameters().get("duration")).toList());

        var oversize = fadeRequest(saved, "fade-invalid", time("15/4"), null);
        assertThrows(BatchException.class, () -> batch.preview(oversize, OperationBatchContext.preview(actor, "test")));
        assertEquals(2, count("timeline.timeline_revision"));

        var retimed = applyPrepared(fadeRequest(saved, "fade-retime", time("3/4"), null));
        var released = saveService.findById(TENANT, applyPrepared(fadeRequest(
                saveService.findById(TENANT, retimed.newRevisionId()), "attack-removed", MediaTime.ZERO, null)).newRevisionId());
        var clip = saveService.findPayloadDocument(TENANT, released.revisionId()).orElseThrow()
                .getTracks().getFirst().clips().getFirst();
        assertEquals(1, clip.getEffects().size());
        assertEquals("audio.fade_out", clip.getEffects().getFirst().effectKey());
        assertEquals("1/2", clip.getEffects().getFirst().parameters().get("duration"));
        var cleared = applyPrepared(fadeRequest(released, "release-removed", null, MediaTime.ZERO));
        assertEquals(digester.digest(doc), digester.digest(
                saveService.findPayloadDocument(TENANT, cleared.newRevisionId()).orElseThrow()));
    }

    private OperationBatchRequest fadeRequest(TimelineRevision base, String id, MediaTime in, MediaTime out) {
        var def = OperationDefinition.V3.SET_AUDIO_FADES;
        var target = new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("clip-a"))),
                SelectionSpec.ExpansionPolicy.EXACT);
        var op = new OperationRequest(def.definitionId(), def.version(), target,
                new OperationParameters.AudioFadeParameters(in, out), base.revisionId(), hash(base), null);
        return new OperationBatchRequest(id,
                new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"), base.revisionId(), List.of(op), null);
    }

    private OperationBatchRequest opacityRequest(TimelineRevision base) {
        var def = OperationDefinition.V3.SET_OPACITY_KEYS;
        var target = new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("clip-a"))), SelectionSpec.ExpansionPolicy.EXACT);
        var keys = new com.example.platform.timeline.semantics.effect.OpacityKeys(time("6/1"), 0, time("7/1"), 1);
        var op = new OperationRequest(def.definitionId(), def.version(), target, new OperationParameters.OpacityParameters(keys),
                base.revisionId(), hash(base), null);
        return new OperationBatchRequest("opacity-one", new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                base.revisionId(), List.of(op), null);
    }

    @Test
    void opacityKeysRollbackSnapshotsPinsAndLedgerAtomically() {
        var base = rangeFixture(false);
        var request = opacityRequest(base);
        var snapshots = jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id");
        var pins = jdbc.queryForList("select * from artifacts.artifact_pin order by revision_id, artifact_id");
        assertRippleRollsBack(base, request);
        assertEquals(snapshots, jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id"));
        assertEquals(pins, jdbc.queryForList("select * from artifacts.artifact_pin order by revision_id, artifact_id"));
    }

    @Test
    void opacityKeysRetainSeparatelyStoredEffectBindingsAndRevisionSemantics() {
        var base = rangeFixture(false);
        var accepted = saveService.findById(TENANT, applyPrepared(opacityRequest(base)).newRevisionId());
        assertEquals(base.semanticContext().effectReference(), accepted.semanticContext().effectReference());
        assertEquals(base.revisionId(), accepted.parentRevisionId());
        var curve = saveService.findPayloadDocument(TENANT, accepted.revisionId()).orElseThrow().getAutomations().getFirst();
        assertEquals("opacity", curve.parameterPath());
        assertEquals("video-basic-clip-a", curve.targetEntityId());
        assertEquals(List.of(time("6/1"),time("7/1")), curve.keyframes().stream().map(k -> k.time()).toList());
        assertNotEquals(base.contentDigest(), accepted.contentDigest());
    }

    private OperationBatchRequest slideRequest(TimelineRevision base) {
        var def = OperationDefinition.V3.SLIDE_CLIP;
        var params = new OperationParameters.SlideParameters("video-main", TimelineClipId.of("left"),
                TimelineClipId.of("clip-a"), TimelineClipId.of("right"), OperationParameters.SignedTimeOffset.parse("+1"));
        var op = new OperationRequest(def.definitionId(), def.version(), new OperationTargetRequest.TimelineTargetRequest(PROJECT),
                params, base.revisionId(), hash(base), null);
        return new OperationBatchRequest("slide-one", new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                base.revisionId(), List.of(op), null);
    }

    @Test
    void slidePreservesBoundEffectsAndWholeTripleUndoRedo() {
        var base = rangeFixture(true);
        var accepted = saveService.findById(TENANT, applyPrepared(slideRequest(base)).newRevisionId());
        assertEquals(base.revisionId(), accepted.parentRevisionId());
        assertEquals(base.semanticContext().effectReference(), accepted.semanticContext().effectReference());
        var effects = BatchRevisionFixture.snapshots(dsl).findById(PROJECT, TENANT,
                accepted.semanticContext().effectReference().snapshotId()).orElseThrow();
        assertEquals(List.of("z-first", "a-second"), effects.entries().stream().map(e -> e.effectInstanceId()).toList());
        assertEquals(List.of("4", "13"), effects.entries().stream().map(e -> e.parameters().getFirst().value()).toList());
        var undone = saveService.findById(TENANT, applyPrepared(restoreRequest("undo-slide", accepted, base)).newRevisionId());
        var redone = saveService.findById(TENANT, applyPrepared(restoreRequest("redo-slide", undone, accepted)).newRevisionId());
        assertEquals(base.semanticContext(), undone.semanticContext());
        assertEquals(accepted.semanticContext(), redone.semanticContext());
    }

    @Test
    void slideRollsBackAllRangesSnapshotsPinsHeadCommandAndOutbox() {
        var base = rangeFixture(true);
        var snapshots = jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id");
        var pins = jdbc.queryForList("select * from artifacts.artifact_pin order by revision_id, artifact_id");
        assertRippleRollsBack(base, slideRequest(base));
        assertEquals(snapshots, jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id"));
        assertEquals(pins, jdbc.queryForList("select * from artifacts.artifact_pin order by revision_id, artifact_id"));
    }

    @Test
    void rollRollsBackBothRangesPinsHeadLedgerAndOutbox() {
        String pin = "a".repeat(64);
        jdbc.update("""
                insert into artifacts.artifact(id,tenant_id,project_id,content_digest,byte_length,
                    media_type,artifact_kind,state,schema_version,created_at)
                values ('roll-source',?,?,?,1024,'VIDEO','SOURCE_MEDIA','AVAILABLE',1,now())
                """, TENANT, PROJECT, pin);
        var left = new TimelineClip("left", "video-stream", "roll-source", pin, time("2/1"),
                time("5/1"), time("1/1"), time("4/1"), "MEDIA_STREAM", ConstantRateTemporalMapping.identity());
        var right = new TimelineClip("right", "video-stream", "roll-source", pin, time("5/1"),
                time("9/1"), time("2/1"), time("6/1"), "MEDIA_STREAM", ConstantRateTemporalMapping.identity());
        var track = new TimelineTrack("video-main", "Video", TrackType.VIDEO, List.of(left, right));
        var source = saveRevision(new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(track), TimelineMetadata.empty()));
        var def = OperationDefinition.V3.ROLL_CUT;
        var op = new OperationRequest(def.definitionId(), def.version(), new OperationTargetRequest.TimelineTargetRequest(PROJECT),
                new OperationParameters.RollCutParameters(track.trackId(), left.getClipId(), right.getClipId(), time("6/1")),
                source.revisionId(), hash(source), null);
        var request = new OperationBatchRequest("failed-roll", new VersionedAggregateRef("TIMELINE",
                TENANT, PROJECT, PROJECT, "main"), source.revisionId(), List.of(op), null);
        var snapshots = jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id");
        long pins = count("artifacts.artifact_pin");
        assertRippleRollsBack(source, request);
        assertEquals(snapshots, jdbc.queryForList("select id, payload_json::text from timeline.timeline_snapshot order by id"));
        assertEquals(pins, count("artifacts.artifact_pin"));
    }

    private void assertRippleRollsBack(TimelineRevision source, OperationBatchRequest request) {
        var actor = mutation().actor();
        var plan = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        long snapshots = count("timeline.timeline_snapshot");
        int events = eventCount("timeline.revision.created");
        org.mockito.Mockito.doAnswer(call -> {
            assertNotNull(call.callRealMethod());
            DSLContext transaction = call.getArgument(1);
            assertEquals(events + 1, transaction.fetchOne("select count(*) from infrastructure.outbox_events where "
                    + "event_type='timeline.revision.created'").get(0, Integer.class));
            assertEquals(2, transaction.fetchOne("select count(*) from timeline.timeline_revision where project_id=?",
                    PROJECT).get(0, Integer.class));
            throw new IllegalStateException("injected failure after ripple revision event");
        }).when(outbox).appendInTransaction(org.mockito.ArgumentMatchers.argThat(
                item -> item.type() == TimelineOutboxEvents.REVISION_CREATED), org.mockito.ArgumentMatchers.any());
        var failure = assertThrows(IllegalStateException.class, () -> batch.commit(request,
                OperationBatchContext.apply(request.batchId(), actor, null, "test", plan.batchDigest())));
        assertEquals("injected failure after ripple revision event", failure.getMessage());
        assertEquals(source.revisionId(), head());
        assertEquals(1, count("timeline.timeline_revision"));
        assertEquals(snapshots, count("timeline.timeline_snapshot"));
        assertEquals(0, count("timeline.apply_command"));
        assertEquals(events, eventCount("timeline.revision.created"));
        System.out.printf("RIPPLE_ROLLBACK command=%s head=%s rows=1 snapshots=%d commands=0 events=%d%n",
                request.batchId(), source.revisionId(), snapshots, events);
    }

    private void assertRippleRejected(OperationBatchRequest request, String diagnostic) {
        var actor = mutation().actor();
        long rows = count("timeline.timeline_revision");
        long commands = count("timeline.apply_command");
        var planned = assertThrows(BatchException.class,
                () -> batch.preview(request, OperationBatchContext.preview(actor, "test")));
        assertTrue(planned.getMessage().contains(diagnostic), planned.getMessage());
        var applied = assertThrows(BatchException.class, () -> batch.commit(request,
                OperationBatchContext.apply(request.batchId(), actor, null, "test", "0".repeat(64))));
        assertTrue(applied.getMessage().contains(diagnostic), applied.getMessage());
        assertEquals(request.baseRevisionId(), head());
        assertEquals(rows, count("timeline.timeline_revision"));
        assertEquals(commands, count("timeline.apply_command"));
    }

    private BatchCommitResult applyPrepared(OperationBatchRequest request) {
        var actor = mutation().actor();
        var plan = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        return batch.commit(request, OperationBatchContext.apply(request.batchId(), actor, null, "test", plan.batchDigest()));
    }

    private static OperationBatchRequest rippleRequest(String id, TimelineRevision source, String clip) {
        var definition = OperationDefinition.V3.RIPPLE_DELETE;
        var target = new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of(clip))), SelectionSpec.ExpansionPolicy.EXACT);
        var operation = new OperationRequest(definition.definitionId(), definition.version(), target,
                new OperationParameters.NoParameters(), source.revisionId(), hash(source), null);
        return new OperationBatchRequest(id, new VersionedAggregateRef("TIMELINE", TENANT, PROJECT, PROJECT, "main"),
                source.revisionId(), List.of(operation), null);
    }

    private TimelineRevision revisionWithEffect(String parent, String radius) {
        return revisionWithEffects(parent, List.of(blur("blur", radius)));
    }

    private static EffectInstance blur(String id, String radius) {
        return new EffectInstance(id, "definition-blur", "1", EffectInstance.EffectMediaType.VIDEO, true,
                new MediaClip.TimeRange(MediaTime.ZERO, MediaTime.ofRational(2, 1)),
                Map.of("radiusPixels", radius), Map.of(), new ClipEffectTarget("video-main", "clip-a"),
                EffectInstance.EffectProvenance.untracked());
    }

    private TimelineRevision revisionWithEffects(String parent, List<EffectInstance> effects) {
        return saveWithEffects(twoClipDocument(), parent, effects);
    }

    private TimelineRevision saveWithEffects(TimelineDocument document, String parent, List<EffectInstance> effects) {
        var definition = new EffectInstance.EffectDefinition("definition-blur", "1", EffectInstance.EffectCategory.GAUSSIAN_BLUR,
                List.of(EffectInstance.EffectMediaType.VIDEO),
                Map.of("radiusPixels", new EffectInstance.ParameterSchema("radiusPixels", "string", null, null, "4", List.of())),
                EffectInstance.EffectTemporalBehavior.PRESERVE_DURATION, List.of("radiusPixels"),
                List.of("video.effect.gaussian-blur"), List.of());
        return saveService.saveRevisionWithEffects(mutation(), parent, document, effects, List.of(definition));
    }

    @Test
    void crossAggregateTargetIsRejectedBeforeAnyWrite() {
        TimelineRevision base = saveRevision(twoClipDocument());
        OperationRequest foreign = new OperationRequest(
                OperationDefinition.V1.MOVE.definitionId(),
                OperationDefinition.V1.MOVE.version(),
                new OperationTargetRequest.ClipSelectionTargetRequest("other-project",
                        new SelectionSpec.ExplicitObjectSelection(
                                List.of(TimelineClipId.of("clip-a"))),
                        SelectionSpec.ExpansionPolicy.EXACT),
                new OperationParameters.MoveParameters(MediaTime.ofRational(1, 1), false),
                base.revisionId(), hash(base), null);
        BatchException failure = assertThrows(BatchException.class,
                () -> commit("batch-cross", base, foreign, null));

        assertEquals(BatchErrorCode.CROSS_AGGREGATE_BATCH_UNSUPPORTED, failure.code());
        assertEquals(1, count("timeline.timeline_revision"));
    }

    // ---- fixtures ----

    private BatchCommitResult commit(String batchId, TimelineRevision base,
                                     OperationRequest only, String message) {
        return commit(batchId, base, only, null, message);
    }

    private BatchCommitResult commit(String batchId, TimelineRevision base,
                                     OperationRequest first, OperationRequest second,
                                     String message) {
        List<OperationRequest> operations = second == null
                ? List.of(first) : List.of(first, second);
        return commitMany(batchId, base, operations, message);
    }

    private BatchCommitResult commitThree(String batchId, TimelineRevision base,
                                          OperationRequest first, OperationRequest second,
                                          OperationRequest third) {
        return commitMany(batchId, base, List.of(first, second, third), null);
    }

    private BatchCommitResult commitMany(String batchId, TimelineRevision base,
                                         List<OperationRequest> operations, String message) {
        VersionedAggregateRef target = new VersionedAggregateRef(
                "TIMELINE", TENANT, PROJECT, PROJECT, "main");
        OperationBatchRequest request = new OperationBatchRequest(
                batchId, target, base.revisionId(), operations, message);
        CanonicalActor actor = CanonicalActor.user(ACTOR, TENANT, Set.of("EDITOR"), "test");
        var preview = batch.preview(request, OperationBatchContext.preview(actor, "test"));
        return batch.commit(request, OperationBatchContext.apply(batchId, actor, null, "test", preview.batchDigest()));
    }

    private TimelineRevision saveRevision(TimelineDocument document) {
        return saveService.saveRevision(mutation(), null, document);
    }

    private TimelineMutationContext mutation() {
        return new TimelineMutationContext(TENANT, PROJECT,
                CanonicalActor.user(ACTOR, TENANT, Set.of("EDITOR"), "test"));
    }

    private static String hash(TimelineRevision revision) {
        return revision.semanticContext().timelineContentDigest();
    }

    private static OperationRequest move(TimelineRevision base, String clipId, String delta) {
        return clipRequest(OperationDefinition.V1.MOVE, base, clipId,
                new OperationParameters.MoveParameters(time(delta), false));
    }

    private static OperationRequest moveAbsolute(TimelineRevision base, String clipId, long start) {
        return clipRequest(OperationDefinition.V1.MOVE, base, clipId,
                new OperationParameters.MoveParameters(MediaTime.ofRational(start, 1), true));
    }

    private static OperationRequest trim(TimelineRevision base, String clipId, String delta) {
        return clipRequest(OperationDefinition.V1.TRIM, base, clipId,
                new OperationParameters.TrimParameters(
                        OperationParameters.TrimParameters.TrimEdge.END, time(delta)));
    }

    private static OperationRequest delete(TimelineRevision base, String clipId) {
        return clipRequest(OperationDefinition.V1.DELETE, base, clipId,
                new OperationParameters.NoParameters());
    }

    private static OperationRequest clipRequest(OperationDefinition definition,
                                                TimelineRevision base, String clipId,
                                                OperationParameters parameters) {
        return new OperationRequest(definition.definitionId(), definition.version(),
                new OperationTargetRequest.ClipSelectionTargetRequest(PROJECT,
                        new SelectionSpec.ExplicitObjectSelection(
                                List.of(TimelineClipId.of(clipId))),
                        SelectionSpec.ExpansionPolicy.EXACT),
                parameters, base.revisionId(), hash(base), null);
    }

    private static MediaTime time(String value) {
        return MediaTime.parse(value);
    }

    private static TimelineDocument twoClipDocumentWithAudio() {
        TimelineDocument video = twoClipDocument();
        AudioMix mix = new AudioMix(AudioMasterBus.master(),
                List.of(AudioRoute.of(AudioMixInput.of("video-main", "clip-a"))));
        return new TimelineDocument(video.getSchemaVersion(), video.getTracks(),
                video.getMetadata(), mix, video.getSemanticRelationships(),
                video.getTextElements(), video.getTransitions(), video.getAutomations());
    }

    private static TimelineDocument twoClipDocument() {
        TimelineClip first = clip("clip-a", 0, 4);
        TimelineClip second = clip("clip-b", 6, 10);
        return new TimelineDocument(
                TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("video-main", "Video", TrackType.VIDEO,
                        List.of(first, second))),
                new TimelineMetadata("batch", "exact-v1", Map.of("matrix", "batch")));
    }

    private static TimelineClip clip(String clipId, long start, long end) {
        return clip(clipId, start, end, false);
    }

    private static TimelineClip clip(String clipId, long start, long end, boolean audio) {
        return new TimelineClip(clipId, audio ? "audio-stream" : "video-stream",
                audio ? "batch-AUDIO" : "batch-VIDEO", (audio ? "c" : "b").repeat(64),
                MediaTime.ofRational(start, 1), MediaTime.ofRational(end, 1),
                MediaTime.ZERO, MediaTime.ofRational(end - start, 1), "MEDIA_STREAM",
                ConstantRateTemporalMapping.of(1, 1, PlaybackDirection.FORWARD));
    }

    private long count(String table) {
        Long value = jdbc.queryForObject(
                "select count(*) from " + table + " where project_id = ?", Long.class, PROJECT);
        return value == null ? 0 : value;
    }

    private String head() {
        return refHead("main");
    }

    private String refHead(String refId) {
        return jdbc.query(
                "select head_revision_id from timeline.timeline_revision_ref where project_id = ? and ref_id = ?",
                rs -> rs.next() ? rs.getString(1) : null, PROJECT, refId);
    }

    private String parentOf(String revisionId) {
        return jdbc.queryForObject(
                "select parent_revision_id from timeline.timeline_revision where id = ?",
                String.class, revisionId);
    }

    /** Test-only authorization double; the real Identity authority is exercised by the product E2E. */
    private static final class StubAuthorization implements AuthorizationDecisionPort {
        private volatile boolean allow = true;

        @Override
        public AuthorizationDecision decide(AuthorizationRequest request) {
            return allow ? AuthorizationDecision.allow("test-allow")
                    : AuthorizationDecision.deny("DENIED", "test-deny");
        }
    }
}
