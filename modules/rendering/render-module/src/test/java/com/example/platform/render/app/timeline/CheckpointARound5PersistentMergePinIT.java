package com.example.platform.render.app.timeline;

import static com.example.platform.typedschema.jooq.generated.artifacts.tables.ArtifactPin.ARTIFACT_PIN;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.TimelineRevision.TIMELINE_REVISION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.platform.artifact.app.ArtifactPinService;
import com.example.platform.artifact.domain.Artifact;
import com.example.platform.artifact.domain.ArtifactKind;
import com.example.platform.artifact.domain.ArtifactMediaType;
import com.example.platform.artifact.domain.ArtifactQueryService;
import com.example.platform.artifact.domain.ArtifactState;
import com.example.platform.artifact.infrastructure.ArtifactPinRepository;
import com.example.platform.render.testsupport.RenderTestSchemaFixture;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.api.serialization.InternalTimelineJson;
import com.example.platform.timeline.app.TimelineDocumentJsonSerializer;
import com.example.platform.timeline.app.TimelineRevisionRefMutation;
import com.example.platform.timeline.canonical.CompositionAspectRatio;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.app.TimelineArtifactPinValidator;
import com.example.platform.timeline.app.TimelineMergeEngine;
import com.example.platform.timeline.diff.merge.preview.TimelineMergePreviewService;
import com.example.platform.timeline.app.TimelineRevisionSaveService;
import com.example.platform.timeline.diff.application.TimelinePatchApplier;
import com.example.platform.timeline.diff.merge.TimelineMergeConflictDetector;
import com.example.platform.timeline.diff.merge.plan.TimelineNonConflictingMergePlanner;
import com.example.platform.timeline.diff.merge.TimelineMergeRequest;
import com.example.platform.timeline.diff.merge.TimelineResolutionIntent;
import com.example.platform.timeline.diff.merge.TimelineConflictType;
import com.example.platform.timeline.diff.merge.TimelineMergeResult;
import com.example.platform.typedschema.jooq.generated.render.tables.Product;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * R5-C10 (CHECKPOINT_A Round 5): PERSISTENT merge path — real PostgreSQL.
 *
 * <p>Uses real revision repository / snapshot service / current-revision
 * service / ArtifactPinService / ArtifactPinRepository / pin validator
 * wiring. The ArtifactQueryService is mocked ONLY at the validation boundary
 * (the persistence-authority seam); artifact rows are real DB rows.
 *
 * <p>SUCCESS: base/source/target revisions saved (pinned), persistent merge
 * creates a NEW merge revision whose exact pin rows exist, head points to the
 * merge revision.
 *
 * <p>FAILURE: the REAL ArtifactPinRepository INSERT fails (ghost artifact FK)
 * inside the merge transaction; the merge revision rolls back, head unchanged,
 * no partial pin rows.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CheckpointARound5PersistentMergePinIT extends PostgresTestContainerSupport {

    private static final String TENANT = "tenant-r5-merge";
    private static final String DIGEST_HEX = "a".repeat(64);

    private static DataSource dataSource;
    private DSLContext dsl;
    private TimelineRevisionRefMutation currentRevisionService;
    private TimelineSnapshotService snapshotService;
    private ArtifactPinService pinService;
    private TimelineMergeEngine mergeEngine;

    @BeforeAll
    void setUpDatabase() {
        dataSource = createDataSource();
        dsl = DSL.using(dataSource, org.jooq.SQLDialect.POSTGRES);
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() {
        RenderTestSchemaFixture.truncate(dsl);
        currentRevisionService = new TimelineRevisionRefMutation(dsl);
        snapshotService = new TimelineSnapshotService(dsl);
        pinService = new ArtifactPinService(new ArtifactPinRepository(dsl));
        TenantContext.set(TENANT);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private void insertProduct(String productId) {
        RenderTestSchemaFixture.insertCanonicalProject(dsl, TENANT, productId);
        dsl.insertInto(Product.PRODUCT)
                .set(Product.PRODUCT.PRODUCT_ID, productId)
                .set(Product.PRODUCT.PRODUCT_TYPE, "video")
                .set(Product.PRODUCT.REPRESENTATION_KIND, "master")
                .set(Product.PRODUCT.STATUS, "REGISTERED")
                .set(Product.PRODUCT.TENANT_ID, TENANT)
                .set(Product.PRODUCT.PROJECT_ID, productId)
                .set(Product.PRODUCT.CREATED_AT, java.time.LocalDateTime.now())
                .set(Product.PRODUCT.UPDATED_AT, java.time.LocalDateTime.now())
                .execute();
    }

    private void insertArtifact(String artifactId, String digest) {
        dsl.insertInto(com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT)
                .set(com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT.ID, artifactId)
                .set(com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT.TENANT_ID, TENANT)
                .set(com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT.CONTENT_DIGEST, digest)
                .set(com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT.BYTE_LENGTH, 1024L)
                .set(com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT.MEDIA_TYPE, "VIDEO")
                .set(com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT.ARTIFACT_KIND, "SOURCE_MEDIA")
                .set(com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT.STATE, "AVAILABLE")
                .set(com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT.SCHEMA_VERSION, 1)
                .set(com.example.platform.typedschema.jooq.generated.artifacts.tables.Artifact.ARTIFACT.CREATED_AT, java.time.LocalDateTime.now())
                .execute();
    }

    // Import fixtures are converted to TimelineDocument before persistence.

    private static com.fasterxml.jackson.databind.node.ObjectNode rangeNode(
            com.fasterxml.jackson.databind.ObjectMapper mapper, long startMs, long durationMs) {
        com.fasterxml.jackson.databind.node.ObjectNode rate = mapper.createObjectNode();
        rate.put("num", 30L);
        rate.put("den", 1L);
        com.fasterxml.jackson.databind.node.ObjectNode start = mapper.createObjectNode();
        start.put("frame", (startMs * 30L) / 1000L);
        start.set("rate", rate);
        com.fasterxml.jackson.databind.node.ObjectNode duration = mapper.createObjectNode();
        duration.put("frame", (durationMs * 30L) / 1000L);
        duration.set("rate", rate);
        com.fasterxml.jackson.databind.node.ObjectNode range = mapper.createObjectNode();
        range.set("start", start);
        range.set("duration", duration);
        return range;
    }

    private static com.fasterxml.jackson.databind.node.ObjectNode clipNode(
            com.fasterxml.jackson.databind.ObjectMapper mapper, String id, long startMs,
            long durationMs, String artifactId, String digest) {
        com.fasterxml.jackson.databind.node.ObjectNode clip = mapper.createObjectNode();
        clip.put("id", id);
        clip.put("assetId", "asset-" + id);
        clip.set("timelineRange", rangeNode(mapper, startMs, durationMs));
        clip.set("sourceRange", rangeNode(mapper, 0L, durationMs));
        com.fasterxml.jackson.databind.node.ObjectNode sb = mapper.createObjectNode();
        sb.put("sourceKind", "MEDIA_STREAM");

        sb.put("mediaStreamId", "stream-" + id);
        sb.put("artifactId", artifactId);
        com.fasterxml.jackson.databind.node.ObjectNode digestNode = mapper.createObjectNode();
        digestNode.put("algorithm", "SHA256");
        digestNode.put("value", digest);
        sb.set("contentDigest", digestNode);
        sb.put("sourceRangeStart", "0/1");
        sb.put("sourceRangeEnd", durationMs + "/1");
        clip.set("sourceBinding", sb);
        return clip;
    }

    private static String internalPayload(
            com.fasterxml.jackson.databind.ObjectMapper mapper, String timelineId,
            long durationMs, String artifactId, String digest) {
        com.fasterxml.jackson.databind.node.ObjectNode root = mapper.createObjectNode();
        root.put("schemaVersion", "1.0");
        root.put("id", timelineId);
        com.fasterxml.jackson.databind.node.ObjectNode composition = mapper.createObjectNode();
        com.fasterxml.jackson.databind.node.ArrayNode trackArray = mapper.createArrayNode();
        com.fasterxml.jackson.databind.node.ObjectNode track = mapper.createObjectNode();
        track.put("id", "v1");
        track.put("type", "VIDEO");
        com.fasterxml.jackson.databind.node.ArrayNode clipArray = mapper.createArrayNode();
        clipArray.add(clipNode(mapper, "c1", 0L, durationMs, artifactId, digest));
        track.set("clips", clipArray);
        trackArray.add(track);
        composition.set("tracks", trackArray);
        root.set("composition", composition);
        try {
            return mapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("internal payload serialization failed", e);
        }
    }

    private void insertRevision(String revId, String projectId, String parentRevId, int revNumber,
            String snapshotId) {
        dsl.insertInto(TIMELINE_REVISION)
                .set(TIMELINE_REVISION.ID, revId)
                .set(TIMELINE_REVISION.PROJECT_ID, projectId)
                .set(TIMELINE_REVISION.TENANT_ID, TENANT)
                .set(TIMELINE_REVISION.PARENT_REVISION_ID, parentRevId)
                .set(TIMELINE_REVISION.REVISION_NUMBER, revNumber)
                .set(TIMELINE_REVISION.SNAPSHOT_ID, snapshotId)
                .set(TIMELINE_REVISION.INTERNAL_REVISION, revNumber)
                .set(TIMELINE_REVISION.CONTENT_HASH,
                        new com.example.platform.timeline.canonical.TimelineContentDigester().digest(
                                TimelineDocumentJsonSerializer.deserialize(
                                        snapshotService.findOwnedById(projectId, TENANT, snapshotId)
                                                .orElseThrow().payloadJson())))
                .set(TIMELINE_REVISION.SCHEMA_VERSION, "timeline-1.0")
                .set(TIMELINE_REVISION.SOURCE, "merge")
                .set(TIMELINE_REVISION.AUTHOR_USER_ID, RenderTestSchemaFixture.SERVER_ACTOR)
                .set(TIMELINE_REVISION.IS_MERGE, false)
                .set(TIMELINE_REVISION.CREATED_AT, java.time.LocalDateTime.now())
                .execute();
    }

    private String persistRevision(String revId, String projectId, String parentRevId, int revNumber,
            String payload) {
        return persistDocument(revId, projectId, parentRevId, revNumber, canonicalPayload(projectId, payload));
    }

    private String persistDocument(String revId, String projectId, String parentRevId, int revNumber,
            String canonicalPayload) {
        String snapshotId = snapshotService.saveTx(
                dsl, projectId, TENANT, canonicalPayload, "timeline-1.0");
        insertRevision(revId, projectId, parentRevId, revNumber, snapshotId);
        if (parentRevId != null) {
            dsl.execute("insert into timeline.timeline_revision_parent "
                            + "(tenant_id, project_id, revision_id, parent_revision_id, parent_order) "
                            + "values (?, ?, ?, ?, 0)",
                    TENANT, projectId, revId, parentRevId);
        }
        dsl.execute("insert into timeline.project_revision_counter (project_id, next_revision_number) "
                        + "values (?, ?) on conflict (project_id) do update set "
                        + "next_revision_number = greatest(project_revision_counter.next_revision_number, excluded.next_revision_number)",
                projectId, revNumber);
        return snapshotId;
    }

    private ArtifactQueryService queryReturning(Artifact artifact) {
        ArtifactQueryService query = mock(ArtifactQueryService.class);
        when(query.getArtifact(anyString(), any())).thenReturn(Optional.of(artifact));
        return query;
    }

    private static Artifact artifactFor(String artifactId, String digest) {
        return new Artifact(new ArtifactId(artifactId), TENANT,
                new ContentDigest(ContentDigest.DigestAlgorithm.SHA_256, digest), 1024L,
                ArtifactMediaType.VIDEO, ArtifactKind.SOURCE_MEDIA, ArtifactState.AVAILABLE,
                1, java.time.Instant.EPOCH);
    }

    private void buildServices(ArtifactQueryService query) {
        TimelineMergePreviewService preview = new TimelineMergePreviewService(new TimelineMergeConflictDetector());
        TimelineArtifactPinValidator pinValidator = new TimelineArtifactPinValidator(query);
        TimelineRevisionSaveService canonicalSave = new TimelineRevisionSaveService(
                dsl,
                currentRevisionService,
                new com.example.platform.timeline.canonical.TimelineContentDigester(),
                snapshotService,
                pinValidator,
                pinService,
                new com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority(
                        new com.example.platform.timeline.semantics.effect.EffectDefinitionVersionRegistry.InMemory(),
                        new com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotStore.InMemory()),
                new com.example.platform.timeline.adapter.JdbcTimelineRevisionSemanticContextStore(dsl),
                new com.example.platform.timeline.app.DefaultTimelineRevisionPersistence(),
                new com.example.platform.timeline.app.TimelineRevisionRefHeadUpdateAdapter(
                        currentRevisionService),
                com.example.platform.render.testsupport.TimelineMutationTestSupport.ALLOW_ALL, org.mockito.Mockito.mock(com.example.platform.outbox.app.OutboxEventService.class));
        mergeEngine = new TimelineMergeEngine(
                new TimelineRevisionRepository(dsl),
                snapshotService,
                canonicalSave,
                new TimelineNonConflictingMergePlanner(preview),
                new TimelinePatchApplier(),
                pinValidator,
                pinService);
    }

    private static String canonicalPayload(String projectId, String importPayload) {
        var candidate = com.example.platform.timeline.app.InternalTimelineCandidateAdapter
                .map(projectId, importPayload);
        var document = com.example.platform.timeline.diff.calculation.TimelineSnapshotConverter
                .toDocument(com.example.platform.timeline.diff.calculation.TimelineSnapshotConverter
                        .toSnapshot(candidate, "fixture"));
        return TimelineDocumentJsonSerializer.serialize(document);
    }

    @Test
    void persistentMergeRegistersExactPinsForNewMergeRevision() {
        String productId = "prod-r5-merge-ok-" + java.util.UUID.randomUUID();
        insertProduct(productId);
        insertArtifact("art-1", DIGEST_HEX);
        buildServices(queryReturning(artifactFor("art-1", DIGEST_HEX)));

        com.fasterxml.jackson.databind.ObjectMapper mapper = InternalTimelineJson.mapper();
        String baseRev = "base-rev";
        String sourceRev = "source-rev";
        String targetRev = "target-rev";
        persistRevision(baseRev, productId, null, 1,
                internalPayload(mapper, "tl-1", 1000L, "art-1", DIGEST_HEX));
        persistRevision(sourceRev, productId, baseRev, 2,
                internalPayload(mapper, "tl-1", 2000L, "art-1", DIGEST_HEX));
        persistRevision(targetRev, productId, baseRev, 3,
                internalPayload(mapper, "tl-1", 1000L, "art-1", DIGEST_HEX));
        assertTrue(currentRevisionService.bootstrap(
                dsl, com.example.platform.timeline.revisioncommand.RevisionRef.main(TENANT, productId),
                targetRev));

        TimelineMergeRequest request = com.example.platform.render.testsupport.TimelineMutationTestSupport.mergeRequest(
                productId, TENANT, baseRev, sourceRev, targetRev,
                RenderTestSchemaFixture.SERVER_ACTOR, "merge");

        TimelineMergeResult result = mergeEngine.merge(request);
        assertEquals(TimelineMergeResult.MergeStatus.MERGED,
                result.status(), "merge must succeed: " + result.summary());
        assertNotNull(result.mergedRevisionId(), "merge must produce a NEW revision id");
        String mergeRevId = result.mergedRevisionId();

        assertEquals(1, dsl.fetchCount(DSL.selectFrom(TIMELINE_REVISION)
                        .where(TIMELINE_REVISION.ID.eq(mergeRevId))),
                "merge revision committed");

        var pins = dsl.selectFrom(ARTIFACT_PIN)
                .where(ARTIFACT_PIN.REVISION_ID.eq(mergeRevId))
                .fetch();
        assertEquals(1, pins.size(), "merge revision must carry its own pin rows");
        assertEquals("art-1", pins.get(0).get(ARTIFACT_PIN.ARTIFACT_ID), "exact artifact id");
        assertEquals(DIGEST_HEX, pins.get(0).get(ARTIFACT_PIN.CONTENT_DIGEST), "exact digest");

        assertEquals(mergeRevId, currentRevisionService.currentHead(dsl, com.example.platform.timeline.revisioncommand.RevisionRef.main(com.example.platform.shared.web.TenantContext.get(), productId)),
                "head must advance to the merge revision");
    }

    @Test
    void persistentMergeRealPinDbFailureRollsBackEverything() {
        // FINAL_CLOSURE_F1 (post-Round-5): TRUE PRODUCTION-PATH failure test.
        // Calls the real TimelineMergeEngine.merge(request) — the exact
        // production public persistent merge entrypoint. The validator
        // (ArtifactQueryService mock seam) reports VALID for EVERY artifact id;
        // the failure occurs at the REAL ArtifactPinRepository INSERT inside
        // the merge's explicit jOOQ write transaction.
        //
        // Two pins in the merged payload:
        //   pin 1 → art-1 (REAL artifact row → its INSERT succeeds in-tx)
        //   pin 2 → ghost-art (NO artifact row → artifact_pin FK fails)
        // After the production merge throws, the whole transaction must roll
        // back: no merge revision, no snapshot, no pin rows (partial-write
        // erasure), head unchanged.
        String productId = "prod-r5-merge-fail-" + java.util.UUID.randomUUID();
        insertProduct(productId);
        insertArtifact("art-1", DIGEST_HEX); // pin 1 insertable
        // Validator answers VALID for EVERY artifact id — the DB decides.
        buildServices(queryReturning(artifactFor("art-1", DIGEST_HEX)));

        com.fasterxml.jackson.databind.ObjectMapper mapper = InternalTimelineJson.mapper();
        String baseRev = "base-rev";
        String sourceRev = "source-rev";
        String targetRev = "target-rev";
        persistRevision(baseRev, productId, null, 1,
                internalPayload(mapper, "tl-1", 1000L, "art-1", DIGEST_HEX));
        // SOURCE carries TWO clips: c1 pinned to art-1 (real row) and c2
        // pinned to ghost-art (no row). The merged payload therefore contains
        // two pins; the second INSERT fails the real FK.
        persistRevision(sourceRev, productId, baseRev, 2,
                twoClipPayload(mapper, "tl-1", "art-1", "ghost-art", DIGEST_HEX));
        persistRevision(targetRev, productId, baseRev, 3,
                internalPayload(mapper, "tl-1", 1000L, "art-1", DIGEST_HEX));
        assertTrue(currentRevisionService.bootstrap(
                dsl, com.example.platform.timeline.revisioncommand.RevisionRef.main(TENANT, productId),
                targetRev));

        long snapshotsBefore = countSnapshots(productId);

        TimelineMergeRequest request = com.example.platform.render.testsupport.TimelineMutationTestSupport.mergeRequest(
                productId, TENANT, baseRev, sourceRev, targetRev,
                RenderTestSchemaFixture.SERVER_ACTOR, "merge");

        assertThrows(Exception.class,
                () -> mergeEngine.merge(request),
                "real production merge must fail when the second pin INSERT hits the DB FK");

        // No merge revision row (rollback).
        assertEquals(0, countRevisions(productId) - 3,
                "merge revision must roll back (exactly the 3 seeded revisions remain)");
        // No snapshot leaked from the failed merge transaction.
        assertEquals(snapshotsBefore, countSnapshots(productId),
                "no leaked snapshot from the failed merge transaction");
        // artifact_pin count for the project = 0 — the seeded revisions were
        // persisted directly (no pin rows) and the merge's pin 1 (art-1, whose
        // INSERT succeeded in-tx) was rolled back together with pin 2's
        // failure. Zero surviving pin rows proves the partial-write erasure.
        assertEquals(0, dsl.fetchCount(DSL.selectFrom(ARTIFACT_PIN)
                        .where(ARTIFACT_PIN.PROJECT_ID.eq(productId))),
                "no partial pin set may survive (merge pin 1 rolled back with pin 2 failure)");
        // Head unchanged.
        assertEquals(targetRev, currentRevisionService.currentHead(dsl, com.example.platform.timeline.revisioncommand.RevisionRef.main(com.example.platform.shared.web.TenantContext.get(), productId)),
                "head must remain at the last saved revision (merge rolled back)");
    }

    @Test
    void differentBindingsForTheSameNewClipLeaveNoMergeEffects() {
        String productId = "prod-conflict-" + java.util.UUID.randomUUID();
        insertProduct(productId);
        insertArtifact("art-1", DIGEST_HEX);
        insertArtifact("art-2", DIGEST_HEX);
        buildServices(queryReturning(artifactFor("art-1", DIGEST_HEX)));
        var mapper = InternalTimelineJson.mapper();
        persistRevision("base", productId, null, 1,
                internalPayload(mapper, "tl-1", 1000L, "art-1", DIGEST_HEX));
        persistRevision("source", productId, "base", 2,
                twoClipPayload(mapper, "tl-1", "art-1", "art-1", DIGEST_HEX));
        persistRevision("target", productId, "base", 3,
                twoClipPayload(mapper, "tl-1", "art-1", "art-2", DIGEST_HEX));
        var ref = com.example.platform.timeline.revisioncommand.RevisionRef.main(TENANT, productId);
        assertTrue(currentRevisionService.bootstrap(dsl, ref, "target"));
        long snapshots = countSnapshots(productId);

        var result = mergeEngine.merge(com.example.platform.render.testsupport.TimelineMutationTestSupport
                .mergeRequest(productId, TENANT, "base", "source", "target",
                        RenderTestSchemaFixture.SERVER_ACTOR, "merge"));

        assertEquals(TimelineMergeResult.MergeStatus.CONFLICTS, result.status());
        assertTrue(result.hasConflicts());
        assertEquals(3, countRevisions(productId));
        assertEquals(snapshots, countSnapshots(productId));
        assertEquals(0, dsl.fetchCount(DSL.selectFrom(ARTIFACT_PIN)
                .where(ARTIFACT_PIN.PROJECT_ID.eq(productId))));
        assertEquals("target", currentRevisionService.currentHead(dsl, ref));
    }

    @Test
    void persistentMergeMovesOnlyTheSecondClipWhenItsIdExtendsTheFirst() {
        String project = "prod-dotted-" + java.util.UUID.randomUUID();
        insertProduct(project);
        insertArtifact("art-1", DIGEST_HEX);
        buildServices(queryReturning(artifactFor("art-1", DIGEST_HEX)));
        var first = new TimelineClip("clip", "stream-a", "art-1", DIGEST_HEX,
                MediaTime.ZERO, MediaTime.ofMillis(1000), MediaTime.ZERO, MediaTime.ofMillis(1000), "MEDIA_STREAM");
        java.util.function.LongFunction<String> payload = start -> {
            var second = new TimelineClip("clip.1", "stream-b", "art-1", DIGEST_HEX,
                    MediaTime.ofMillis(start), MediaTime.ofMillis(start + 1000),
                    MediaTime.ZERO, MediaTime.ofMillis(1000), "MEDIA_STREAM");
            return TimelineDocumentJsonSerializer.serialize(new TimelineDocument(
                    TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(new TimelineTrack(
                            "video.1", "Video", TrackType.VIDEO, List.of(first, second))), TimelineMetadata.empty()));
        };
        persistDocument("base", project, null, 1, payload.apply(1000));
        persistDocument("source", project, "base", 2, payload.apply(1500));
        persistDocument("target", project, "base", 3, payload.apply(1000));
        var ref = com.example.platform.timeline.revisioncommand.RevisionRef.main(TENANT, project);
        assertTrue(currentRevisionService.bootstrap(dsl, ref, "target"));
        var result = mergeEngine.merge(com.example.platform.render.testsupport.TimelineMutationTestSupport
                .mergeRequest(project, TENANT, "base", "source", "target",
                        RenderTestSchemaFixture.SERVER_ACTOR, "merge"));
        assertEquals(TimelineMergeResult.MergeStatus.MERGED, result.status());
        assertEquals(result.mergedRevisionId(), currentRevisionService.currentHead(dsl, ref));
        var row = new TimelineRevisionRepository(dsl)
                .findOwnedById(result.mergedRevisionId(), project, TENANT).orElseThrow();
        var snapshot = snapshotService.findOwnedById(project, TENANT, row.snapshotId()).orElseThrow();
        var clips = TimelineDocumentJsonSerializer.deserialize(snapshot.payloadJson()).getTracks().getFirst().clips();
        assertEquals(List.of("clip", "clip.1"), clips.stream().map(c -> c.getClipId().value()).toList());
        assertEquals(List.of(MediaTime.ZERO, MediaTime.ofMillis(1500)),
                clips.stream().map(TimelineClip::getStartTime).toList());
        assertEquals(List.of(MediaTime.ofMillis(1000), MediaTime.ofMillis(2500)),
                clips.stream().map(TimelineClip::getEndTime).toList());
    }

    @Test
    void reloadCombinesExactMetadataReplacementWithIndependentAspectChange() {
        String project = "prod-meta-" + java.util.UUID.randomUUID();
        insertProduct(project);
        insertArtifact("art-1", DIGEST_HEX);
        buildServices(queryReturning(artifactFor("art-1", DIGEST_HEX)));
        var doc = TimelineDocumentJsonSerializer.deserialize(canonicalPayload(project,
                internalPayload(InternalTimelineJson.mapper(), "tl-1", 1000L, "art-1", DIGEST_HEX)));
        var original = java.util.Map.of("removed", "delete me");
        var edited = java.util.Map.of(" x=a, b ", " 值, timelineDocument.title=wrong ");
        var aspect = new CompositionAspectRatio(9, 16);
        var requested = new TimelineMetadata(" title, a=b ", "{x=y, z}", edited);
        java.util.function.Function<TimelineMetadata, String> payload = metadata ->
                TimelineDocumentJsonSerializer.serialize(new TimelineDocument(
                        doc.getSchemaVersion(), doc.getTracks(), metadata));
        persistDocument("base", project, null, 1, payload.apply(new TimelineMetadata("", "", original)));
        persistDocument("source", project, "base", 2, payload.apply(requested));
        persistDocument("target", project, "base", 3,
                payload.apply(new TimelineMetadata("", "", original, aspect)));
        var ref = com.example.platform.timeline.revisioncommand.RevisionRef.main(TENANT, project);
        assertTrue(currentRevisionService.bootstrap(dsl, ref, "target"));

        var result = mergeEngine.merge(com.example.platform.render.testsupport.TimelineMutationTestSupport
                .mergeRequest(project, TENANT, "base", "source", "target",
                        RenderTestSchemaFixture.SERVER_ACTOR, "merge"));

        assertEquals(TimelineMergeResult.MergeStatus.MERGED, result.status());
        assertEquals(result.mergedRevisionId(), currentRevisionService.currentHead(dsl, ref));
        var row = new TimelineRevisionRepository(dsl)
                .findOwnedById(result.mergedRevisionId(), project, TENANT).orElseThrow();
        var snapshot = snapshotService.findOwnedById(project, TENANT, row.snapshotId()).orElseThrow();
        var reloaded = TimelineDocumentJsonSerializer.deserialize(snapshot.payloadJson());
        assertEquals(new TimelineMetadata(requested.title(), requested.description(), edited, aspect),
                reloaded.getMetadata());
    }

    @Test
    void chooseSourceOnceForBothMetadataOperations() {
        resolveTitle(true);
    }

    @Test
    void chooseTargetOnceForBothMetadataOperations() {
        resolveTitle(false);
    }

    private void resolveTitle(boolean chooseSource) {
        String project = "prod-choice-" + java.util.UUID.randomUUID();
        insertProduct(project);
        insertArtifact("art-1", DIGEST_HEX);
        buildServices(queryReturning(artifactFor("art-1", DIGEST_HEX)));
        var doc = TimelineDocumentJsonSerializer.deserialize(canonicalPayload(project,
                internalPayload(InternalTimelineJson.mapper(), "tl-1", 1000L, "art-1", DIGEST_HEX)));
        int number = 0;
        for (String title : List.of("base", "source", "target")) {
            var branch = new TimelineDocument(doc.getSchemaVersion(), doc.getTracks(),
                    new TimelineMetadata(title, "", java.util.Map.of()));
            persistDocument(title, project, number == 0 ? null : "base", ++number,
                    TimelineDocumentJsonSerializer.serialize(branch));
        }
        var ref = com.example.platform.timeline.revisioncommand.RevisionRef.main(TENANT, project);
        assertTrue(currentRevisionService.bootstrap(dsl, ref, "target"));
        var request = com.example.platform.render.testsupport.TimelineMutationTestSupport
                .mergeRequest(project, TENANT, "base", "source", "target",
                        RenderTestSchemaFixture.SERVER_ACTOR, "merge");
        var pending = mergeEngine.merge(request);
        assertEquals(TimelineMergeResult.MergeStatus.CONFLICTS, pending.status());
        assertEquals(1, pending.conflicts().size());
        var conflict = pending.conflicts().getFirst();
        var entity = conflict.entityRef();
        assertEquals("timeline.metadata", entity.id());
        assertEquals(TimelineConflictType.METADATA_CONFLICT, conflict.conflictType());
        var wrong = TimelineResolutionIntent.useSource(entity, TimelineConflictType.CLIP_RANGE_CONFLICT);
        assertEquals(TimelineMergeResult.MergeStatus.CONFLICTS,
                mergeEngine.merge(request, java.util.Map.of(entity.id(), wrong)).status());
        assertEquals(3, countRevisions(project));
        assertEquals("target", currentRevisionService.currentHead(dsl, ref));

        var choice = chooseSource ? TimelineResolutionIntent.useSource(entity, conflict.conflictType())
                : TimelineResolutionIntent.useTarget(entity, conflict.conflictType());
        var result = mergeEngine.merge(request, java.util.Map.of(chooseSource ? entity.id() : entity.key(), choice));
        assertEquals(TimelineMergeResult.MergeStatus.MERGED, result.status());
        assertEquals(4, countRevisions(project));
        assertEquals(result.mergedRevisionId(), currentRevisionService.currentHead(dsl, ref));
        var row = new TimelineRevisionRepository(dsl)
                .findOwnedById(result.mergedRevisionId(), project, TENANT).orElseThrow();
        var snapshot = snapshotService.findOwnedById(project, TENANT, row.snapshotId()).orElseThrow();
        assertEquals(chooseSource ? "source" : "target",
                TimelineDocumentJsonSerializer.deserialize(snapshot.payloadJson()).getMetadata().title());
        assertEquals(1, dsl.fetchCount(DSL.selectFrom(ARTIFACT_PIN)
                .where(ARTIFACT_PIN.REVISION_ID.eq(result.mergedRevisionId()))));
    }

    private long countRevisions(String productId) {
        return dsl.fetchCount(DSL.selectFrom(TIMELINE_REVISION)
                .where(TIMELINE_REVISION.PROJECT_ID.eq(productId)));
    }

    private long countSnapshots(String productId) {
        return dsl.fetchCount(DSL.selectFrom(
                        com.example.platform.typedschema.jooq.generated.timeline.tables.TimelineSnapshot.TIMELINE_SNAPSHOT)
                .where(com.example.platform.typedschema.jooq.generated.timeline.tables.TimelineSnapshot.TIMELINE_SNAPSHOT.PROJECT_ID.eq(productId)));
    }

    /** Internal payload with TWO clips pinned to two different artifacts. */
    private static String twoClipPayload(
            com.fasterxml.jackson.databind.ObjectMapper mapper, String timelineId,
            String artifactId1, String artifactId2, String digest) {
        com.fasterxml.jackson.databind.node.ObjectNode root = mapper.createObjectNode();
        root.put("schemaVersion", "1.0");
        root.put("id", timelineId);
        com.fasterxml.jackson.databind.node.ObjectNode composition = mapper.createObjectNode();
        com.fasterxml.jackson.databind.node.ArrayNode trackArray = mapper.createArrayNode();
        com.fasterxml.jackson.databind.node.ObjectNode track = mapper.createObjectNode();
        track.put("id", "v1");
        track.put("type", "VIDEO");
        com.fasterxml.jackson.databind.node.ArrayNode clipArray = mapper.createArrayNode();
        clipArray.add(clipNode(mapper, "c1", 0L, 1000L, artifactId1, digest));
        clipArray.add(clipNode(mapper, "c2", 1000L, 1000L, artifactId2, digest));
        track.set("clips", clipArray);
        trackArray.add(track);
        composition.set("tracks", trackArray);
        root.set("composition", composition);
        try {
            return mapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("internal payload serialization failed", e);
        }
    }
}
