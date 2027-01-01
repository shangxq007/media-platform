package com.example.platform.render.app.timeline;

import com.example.platform.timeline.app.TimelineRevisionRefMutation;import com.example.platform.timeline.api.composition.TimelineCanonicalRejectionException;import com.example.platform.timeline.app.TimelineRevisionSaveService;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.app.DefaultTimelineRevisionPersistence;
import com.example.platform.timeline.app.TimelineRevisionRefHeadUpdateAdapter;

import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.render.domain.interchange.TimelineSpec;
import com.example.platform.render.domain.interchange.TimelineScriptParser;
import com.example.platform.timeline.version.TimelineConflictException;
import com.example.platform.render.testsupport.RenderTestSchemaFixture;
import com.example.platform.render.testsupport.TimelinePinFixture;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.example.platform.typedschema.jooq.generated.render.tables.Product.PRODUCT;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.TimelineRevision.TIMELINE_REVISION;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.TimelineSnapshot.TIMELINE_SNAPSHOT;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Contract P snapshot-payload integration tests (real PostgreSQL Testcontainers).
 * Proves: valid E1 save writes the governed payload row; rejection leaves zero
 * partial rows; restore copies the payload; the saved payload resolves through
 * the existing snapshot authority and is render-parseable.
 */
class TimelineRevisionSaveServiceSnapshotIntegrationTest extends PostgresTestContainerSupport {

    private static final String TENANT = "tenant-timeline-snapshot-it";
    private static DataSource dataSource;
    private static DSLContext dsl;
    private TimelineRevisionSaveService saveService;
    private TimelineSnapshotService snapshotService;
    private TimelineRevisionRefMutation currentRevisionService;
    private TimelineContentDigester digester;

    @BeforeAll
    static void setUpDatabase() {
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
        TenantContext.set(TENANT);
        digester = new TimelineContentDigester();
        currentRevisionService = new TimelineRevisionRefMutation(dsl);
        snapshotService = new TimelineSnapshotService(dsl);
        saveService = new TimelineRevisionSaveService(dsl, currentRevisionService, digester, snapshotService,
                TimelinePinFixture.validator(dsl), TimelinePinFixture.pins(dsl), effectAuthority(), revisionSemanticContextStore(), new DefaultTimelineRevisionPersistence(), new TimelineRevisionRefHeadUpdateAdapter(currentRevisionService), com.example.platform.render.testsupport.TimelineMutationTestSupport.ALLOW_ALL, org.mockito.Mockito.mock(com.example.platform.outbox.app.OutboxEventService.class));
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    @Test
    void validSave_writesSnapshotPayload_throughSoleAuthority() {
        String productId = "prod-snap-" + java.util.UUID.randomUUID();
        insertProduct(productId);
        var doc = createSampleDocument();

        var revision = com.example.platform.render.testsupport.TimelineMutationTestSupport.save(saveService,
                TENANT, productId, null, doc, RenderTestSchemaFixture.SERVER_ACTOR);

        // Exactly one snapshot payload row for the project.
        long snapshotRows = dsl.selectCount().from(TIMELINE_SNAPSHOT)
                .where(TIMELINE_SNAPSHOT.PROJECT_ID.eq(productId)).fetchOne(0, Long.class);
        // ROADMAP20 authority-integration: exactly THREE governed rows — the
        // timeline snapshot payload + the durable Effect snapshot (esnap_) +
        // the revision semantic context (revctx_).
        assertEquals(3L, snapshotRows, "valid E1 save must write exactly 3 governed rows (snap + esnap + revctx)");
        // Revision references the payload row (the payload row id, not the revision id).
        String persistedSnapshotId = dsl.select(TIMELINE_REVISION.SNAPSHOT_ID).from(TIMELINE_REVISION)
                .where(TIMELINE_REVISION.ID.eq(revision.revisionId())).fetchOne(TIMELINE_REVISION.SNAPSHOT_ID);
        assertTrue(persistedSnapshotId.startsWith("snap"),
                "SNAPSHOT_ID must reference the payload row written by TimelineSnapshotService");
        // Payload present and digest-equivalent.
        Optional<String> payload = payloadOf(persistedSnapshotId);
        assertTrue(payload.isPresent(), "revision must never be visible without its payload");
        assertEquals(digester.digest(doc), revision.semanticContext().timelineContentDigest(),
                "contentDigest is the FULL revision semantic digest; the Timeline-only digest lives in the context");
        // One revision row, current pointer updated.
        long revisionRows = dsl.selectCount().from(TIMELINE_REVISION)
                .where(TIMELINE_REVISION.PROJECT_ID.eq(productId)).fetchOne(0, Long.class);
        assertEquals(1L, revisionRows);
    }

    @Test
    void invalidSave_leavesZeroPartialRows() {
        String productId = "prod-invalid-" + java.util.UUID.randomUUID();
        insertProduct(productId);
        var invalid = createDocumentWithDuplicateTrackIds();

        assertThrows(TimelineCanonicalRejectionException.class,
                () -> com.example.platform.render.testsupport.TimelineMutationTestSupport.save(saveService,
                        TENANT, productId, null, invalid, RenderTestSchemaFixture.SERVER_ACTOR));

        long snapshotRows = dsl.selectCount().from(TIMELINE_SNAPSHOT)
                .where(TIMELINE_SNAPSHOT.PROJECT_ID.eq(productId)).fetchOne(0, Long.class);
        long revisionRows = dsl.selectCount().from(TIMELINE_REVISION)
                .where(TIMELINE_REVISION.PROJECT_ID.eq(productId)).fetchOne(0, Long.class);
        assertEquals(0L, snapshotRows, "canonical rejection must write zero snapshot rows");
        assertEquals(0L, revisionRows, "canonical rejection must write zero revision rows");
    }

    @Test
    void explicitOwnerCanonicalSave_doesNotDependOnAmbientTenantContext() {
        String productId = "prod-no-tenant-" + java.util.UUID.randomUUID();
        insertProduct(productId);
        TenantContext.clear();

        var revision = com.example.platform.render.testsupport.TimelineMutationTestSupport.save(saveService,
                TENANT, productId, null, createSampleDocument(),
                RenderTestSchemaFixture.SERVER_ACTOR);

        assertNotNull(revision.revisionId());
        assertEquals(TENANT, dsl.select(TIMELINE_REVISION.TENANT_ID)
                .from(TIMELINE_REVISION)
                .where(TIMELINE_REVISION.ID.eq(revision.revisionId()))
                .fetchOne(TIMELINE_REVISION.TENANT_ID));
    }

    @Test
    void conflict_leavesNoOrphanSnapshotPayload() {
        String productId = "prod-conflict-" + java.util.UUID.randomUUID();
        insertProduct(productId);
        var doc = createSampleDocument();
        com.example.platform.render.testsupport.TimelineMutationTestSupport.save(saveService,
                TENANT, productId, null, doc, RenderTestSchemaFixture.SERVER_ACTOR);

        // Expected current revision mismatch -> conflict, no writes.
        assertThrows(TimelineConflictException.class,
                () -> com.example.platform.render.testsupport.TimelineMutationTestSupport.save(saveService,
                        TENANT, productId, "stale-revision", doc,
                        RenderTestSchemaFixture.SERVER_ACTOR));

        long snapshotRows = dsl.selectCount().from(TIMELINE_SNAPSHOT)
                .where(TIMELINE_SNAPSHOT.PROJECT_ID.eq(productId)).fetchOne(0, Long.class);
        assertEquals(3L, snapshotRows, "conflict must not leave an orphan snapshot payload (3 governed rows from the first save)");
    }

    @Test
    void restoreRevision_writesCopiedPayload() {
        String productId = "prod-restore-" + java.util.UUID.randomUUID();
        insertProduct(productId);
        var doc = createSampleDocument();
        var original = com.example.platform.render.testsupport.TimelineMutationTestSupport.save(saveService,
                TENANT, productId, null, doc, RenderTestSchemaFixture.SERVER_ACTOR);
        String originalPayload = payloadOf(snapshotIdOf(original.revisionId())).orElseThrow();

        var restored = com.example.platform.render.testsupport.TimelineMutationTestSupport.restore(saveService,
                TENANT, productId, original.revisionId(), original.revisionId(),
                RenderTestSchemaFixture.SERVER_ACTOR);

        // Restored revision carries a NEW snapshot row with the copied payload.
        long snapshotRows = dsl.selectCount().from(TIMELINE_SNAPSHOT)
                .where(TIMELINE_SNAPSHOT.PROJECT_ID.eq(productId)).fetchOne(0, Long.class);
        // restore writes a NEW timeline snapshot row + NEW revctx row; the
        // restored revision reuses the SAME immutable Effect snapshot (esnap_
        // idempotent — no new esnap row).
        assertEquals(5L, snapshotRows);
        String restoredPayload = payloadOf(snapshotIdOf(restored.revisionId())).orElseThrow();
        assertEquals(originalPayload, restoredPayload, "restore must copy the governed payload");
        long revisionRows = dsl.selectCount().from(TIMELINE_REVISION)
                .where(TIMELINE_REVISION.PROJECT_ID.eq(productId)).fetchOne(0, Long.class);
        assertEquals(2L, revisionRows);
    }

    @Test
    void savedPayload_isResolvableAndRenderParseable() {
        String productId = "prod-parse-" + java.util.UUID.randomUUID();
        insertProduct(productId);
        var doc = createSampleDocument();
        var revision = com.example.platform.render.testsupport.TimelineMutationTestSupport.save(saveService,
                TENANT, productId, null, doc, RenderTestSchemaFixture.SERVER_ACTOR);

        String payload = payloadOf(snapshotIdOf(revision.revisionId())).orElseThrow();
        TimelineScriptParser parser = new TimelineScriptParser();
        Optional<TimelineSpec> spec = parser.parse(payload);
        assertTrue(spec.isPresent(), "saved payload must parse through the production render parser");
        assertFalse(spec.get().tracks().isEmpty(), "parsed spec must carry the document tracks");
    }

    private String snapshotIdOf(String revisionId) {
        return dsl.select(TIMELINE_REVISION.SNAPSHOT_ID).from(TIMELINE_REVISION)
                .where(TIMELINE_REVISION.ID.eq(revisionId)).fetchOne(TIMELINE_REVISION.SNAPSHOT_ID);
    }

    private void insertProduct(String productId) {
        RenderTestSchemaFixture.insertCanonicalProject(dsl, TENANT, productId);
        TimelinePinFixture.insertSource(dsl, TENANT, productId);
        dsl.insertInto(PRODUCT)
                .set(PRODUCT.PRODUCT_ID, productId)
                .set(PRODUCT.PRODUCT_TYPE, "video")
                .set(PRODUCT.REPRESENTATION_KIND, "master")
                .set(PRODUCT.STATUS, "REGISTERED")
                .set(PRODUCT.TENANT_ID, TENANT)
                .set(PRODUCT.PROJECT_ID, productId)
                .set(PRODUCT.CREATED_AT, java.time.LocalDateTime.now())
                .set(PRODUCT.UPDATED_AT, java.time.LocalDateTime.now())
                .execute();
    }

    private TimelineDocument createSampleDocument() {
        var clip = new TimelineClip("clip-1",
                TimelinePinFixture.STREAM, TimelinePinFixture.ARTIFACT, TimelinePinFixture.DIGEST,
                MediaTime.ofRational(0, 1), MediaTime.ofRational(10, 1), MediaTime.ZERO, MediaTime.ofRational(10, 1), "MEDIA_STREAM");
        var track = new TimelineTrack("track-1", "Main", TrackType.VIDEO, List.of(clip));
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(track), new TimelineMetadata("Test", "", Map.of()));
    }

    private TimelineDocument createDocumentWithDuplicateTrackIds() {
        var clip = new TimelineClip("clip-1",
                TimelinePinFixture.STREAM, TimelinePinFixture.ARTIFACT, TimelinePinFixture.DIGEST,
                MediaTime.ofRational(0, 1), MediaTime.ofRational(10, 1), MediaTime.ZERO, MediaTime.ofRational(10, 1), "MEDIA_STREAM");
        var trackA = new TimelineTrack("dup-track", "A", TrackType.VIDEO, List.of(clip));
        var trackB = new TimelineTrack("dup-track", "B", TrackType.AUDIO, List.of(clip));
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(trackA, trackB), new TimelineMetadata("Test", "", Map.of()));
    }
    private com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority effectAuthority() {
        // AI14/AI15: production authority wiring — durable Jdbc store + registry.
        return new com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority(
                new com.example.platform.timeline.adapter.JdbcEffectDefinitionVersionRegistry(dsl),
                new com.example.platform.timeline.adapter.JdbcEffectSemanticSnapshotStore(dsl));
    }

    private com.example.platform.timeline.adapter.JdbcTimelineRevisionSemanticContextStore revisionSemanticContextStore() {
        return new com.example.platform.timeline.adapter.JdbcTimelineRevisionSemanticContextStore(dsl);
    }



    private Optional<String> payloadOf(String snapshotId) {
        return Optional.ofNullable(dsl.select(com.example.platform.typedschema.jooq.generated.timeline.tables.TimelineSnapshot.TIMELINE_SNAPSHOT.PAYLOAD_JSON)
                .from(com.example.platform.typedschema.jooq.generated.timeline.tables.TimelineSnapshot.TIMELINE_SNAPSHOT)
                .where(com.example.platform.typedschema.jooq.generated.timeline.tables.TimelineSnapshot.TIMELINE_SNAPSHOT.ID.eq(snapshotId))
                .fetchOne(com.example.platform.typedschema.jooq.generated.timeline.tables.TimelineSnapshot.TIMELINE_SNAPSHOT.PAYLOAD_JSON));
    }
}
