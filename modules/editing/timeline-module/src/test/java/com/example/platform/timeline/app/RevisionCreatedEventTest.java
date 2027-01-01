package com.example.platform.timeline.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.outbox.app.OutboxEventRouter;
import com.example.platform.outbox.app.OutboxEventService;
import com.example.platform.outbox.app.PostgresNotificationService;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.timeline.adapter.JdbcEffectDefinitionVersionRegistry;
import com.example.platform.timeline.adapter.JdbcEffectSemanticSnapshotStore;
import com.example.platform.timeline.adapter.JdbcTimelineRevisionSemanticContextStore;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.api.event.TimelineOutboxEvents;
import com.example.platform.timeline.api.event.TimelineRevisionCreatedEvent;
import com.example.platform.timeline.revisioncommand.RevisionRef;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.semantics.effect.EffectSemanticSnapshotAuthority;
import com.example.platform.timeline.version.TimelineConflictException;
import com.example.platform.timeline.version.TimelineRevision;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * REVISION-CREATED-EVENT: the canonical revision creation path
 * ({@code TimelineRevisionSaveService.saveRevisionInternal}) must append a
 * {@code REVISION_CREATED} outbox event in the SAME physical transaction as the
 * revision/ref/HEAD write.
 *
 * <p>Use the PG18 launcher's migrated database and the real
 * {@link OutboxEventService} + {@link OutboxEventRouter}; the assertions read the
 * actual {@code outbox_events} rows.
 */
class RevisionCreatedEventTest extends PostgresTestContainerSupport {

    private static final String TENANT = "tenant-rce";
    private static final String EVENT_TYPE = "timeline.revision.created";

    private static DataSource dataSource;
    private static DSLContext dsl;
    private OutboxEventService outbox;

    private TimelineRevisionSaveService service;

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
        outbox = org.mockito.Mockito.spy(new OutboxEventService(dsl, 3,
                new PostgresNotificationService(new JdbcTemplate(dataSource)),
                new OutboxEventRouter(List.of(new TimelineOutboxEvents()))));
        TenantContext.set(TENANT);
        service = new TimelineRevisionSaveService(
                dsl,
                new TimelineRevisionRefMutation(dsl),
                new TimelineContentDigester(),
                new TimelineSnapshotService(dsl),
                org.mockito.Mockito.mock(TimelineArtifactPinValidator.class),
                org.mockito.Mockito.mock(com.example.platform.artifact.app.ArtifactPinService.class),
                new EffectSemanticSnapshotAuthority(
                        new JdbcEffectDefinitionVersionRegistry(dsl),
                        new JdbcEffectSemanticSnapshotStore(dsl)),
                new JdbcTimelineRevisionSemanticContextStore(dsl),
                new DefaultTimelineRevisionPersistence(),
                new TimelineRevisionRefHeadUpdateAdapter(new TimelineRevisionRefMutation(dsl)),
                TestTimelineMutationContexts.ALLOW_ALL,
                outbox);
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    @Test
    void revisionCreatedEventAppendedOnCommit() {
        String productId = seedProduct();

        TimelineRevision revision = save(productId, null, sampleDocument());

        assertEquals(1, revisionCreatedCount(revision.revisionId()),
                "exactly one REVISION_CREATED row for the committed revision");
    }

    @Test
    void revisionCreatedEventNotAppendedOnRollback() {
        String productId = seedProduct();
        TimelineRevision first = save(productId, null, sampleDocument());
        assertEquals(1, revisionCreatedCount(first.revisionId()));

        long committed = totalRevisionCreatedCount();
        // Second save with a stale expected head (null again) fails inside the
        // canonical transaction (HEAD CAS) and rolls the whole write back.
        assertThrows(TimelineConflictException.class,
                () -> save(productId, null, sampleDocument()));

        assertUnchanged(productId, first, committed);
    }

    @Test
    void failureAfterAppendRollsBackEventAndRevisionTogether() {
        String productId = seedProduct();
        TimelineRevision first = save(productId, null, sampleDocument());
        long committed = totalRevisionCreatedCount();
        var failure = new IllegalStateException("after outbox insert");
        org.mockito.Mockito.doAnswer(call -> {
            String eventId = (String) call.callRealMethod();
            DSLContext tx = call.getArgument(1);
            assertEquals(EVENT_TYPE, tx.fetchSingle(
                    "select event_type from infrastructure.outbox_events where id = ?", eventId)
                    .get(0, String.class));
            throw failure;
        }).when(outbox).appendInTransaction(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.junit.jupiter.api.Assertions.assertSame(failure, assertThrows(IllegalStateException.class,
                () -> save(productId, first.revisionId(), sampleDocument())));
        assertUnchanged(productId, first, committed);
    }

    private void assertUnchanged(String projectId, TimelineRevision first, long committed) {
        assertEquals(committed, totalRevisionCreatedCount(), "rolled back event must not be visible");
        assertEquals(1, revisionCreatedCount(first.revisionId()));
        assertEquals(first.revisionId(), service.findEditingRefHead(RevisionRef.main(TENANT, projectId)));
        assertEquals(first.revisionId(), dsl.fetchSingle(
                "select id from timeline.timeline_revision where tenant_id = ? and project_id = ?",
                TENANT, projectId).get(0, String.class));
    }

    @Test
    void revisionCreatedEventHasCorrectPayload() {
        String productId = seedProduct();

        TimelineRevision revision = save(productId, null, sampleDocument());

        var row = dsl.fetchSingle(
                "select aggregate_type, aggregate_id, event_type, event_version, payload "
                        + "from infrastructure.outbox_events where event_type = ? and aggregate_id = ?",
                EVENT_TYPE, revision.revisionId());
        assertEquals("timeline_revision", row.get("aggregate_type"));
        assertEquals(revision.revisionId(), row.get("aggregate_id"));
        assertEquals(EVENT_TYPE, row.get("event_type"));
        assertEquals(2, row.get("event_version"));

        var decoded = new OutboxEventRouter(List.of(new TimelineOutboxEvents())).decode(
                row.get("event_type", String.class), row.get("event_version", Integer.class),
                row.get("aggregate_type", String.class), row.get("aggregate_id", String.class),
                row.get("payload", String.class));
        assertEquals(TENANT, decoded.tenantId());
        var fact = org.junit.jupiter.api.Assertions.assertInstanceOf(TimelineRevisionCreatedEvent.class, decoded.payload());
        assertEquals(TENANT, fact.tenantId());
        assertEquals(productId, fact.projectId());
        assertEquals(revision.revisionId(), fact.revisionId());
        assertEquals(1, fact.revisionNumber());
        assertEquals("actor-rce", fact.author());
        assertEquals("api", fact.source());
        assertEquals(false, fact.isMerge());
        assertNotNull(fact.occurredAt());
    }

    private String seedProduct() {
        String productId = "prod-rce-" + java.util.UUID.randomUUID();
        dsl.execute("insert into identity.tenant (id, name, status, created_at) values (?, ?, 'ACTIVE', now()) "
                        + "on conflict (id) do nothing",
                TENANT, "rce-tenant");
        dsl.execute("insert into identity.project (id, tenant_id, name, description, status, created_at) "
                        + "values (?, ?, ?, ?, ?, now())",
                productId, TENANT, "rce-project", "", "ACTIVE");
        dsl.execute("insert into render.product (product_id, product_type, representation_kind, status, "
                        + "tenant_id, project_id, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, now(), now())",
                productId, "video", "master", "REGISTERED", TENANT, productId);
        return productId;
    }

    private TimelineRevision save(String productId, String expectedHead, TimelineDocument document) {
        return service.saveRevision(TestTimelineMutationContexts.user(TENANT, productId, "actor-rce"),
                expectedHead, document);
    }

    private long revisionCreatedCount(String revisionId) {
        Integer count = dsl.fetchOne(
                "select count(*) from infrastructure.outbox_events where event_type = ? and aggregate_id = ?",
                EVENT_TYPE, revisionId).get(0, Integer.class);
        return count == null ? 0 : count;
    }

    private long totalRevisionCreatedCount() {
        Integer count = dsl.fetchOne(
                "select count(*) from infrastructure.outbox_events where event_type = ?", EVENT_TYPE)
                .get(0, Integer.class);
        return count == null ? 0 : count;
    }

    private static TimelineDocument sampleDocument() {
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(), new TimelineMetadata("Test", "", Map.of()));
    }
}
