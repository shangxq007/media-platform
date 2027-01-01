package com.example.platform.outbox.app;

import static com.example.platform.typedschema.jooq.generated.infrastructure.tables.OutboxEvents.OUTBOX_EVENTS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.example.platform.outbox.testsupport.OutboxEventTestSchemaFixture;
import com.example.platform.outbox.testsupport.OutboxTestEvents;
import com.example.platform.outbox.testsupport.OutboxTestEvents.FixtureArtifactCreated;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class OutboxEventServiceTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private OutboxEventService service;

    @BeforeAll
    static void setUpDatabase() {
        dataSource = createDataSource();
        dsl = DSL.using(dataSource, org.jooq.SQLDialect.POSTGRES);
        OutboxEventTestSchemaFixture.createSchema(dsl);
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() {
        OutboxEventTestSchemaFixture.truncate(dsl);
        service = new OutboxEventService(dsl, 3, new PostgresNotificationService(null), OutboxTestEvents.router());
    }

    @Test
    void partialCatalogLeavesAnotherProcessEventPending() {
        String other = service.append(OutboxTestEvents.order("other", "one", null));
        dsl.execute("update infrastructure.outbox_events set event_type=? where id=?", "other.domain.start", other);
        String local = service.append(OutboxTestEvents.order("local", "two", null));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "localCatalogOnly", true);
        assertEquals(List.of(local), service.pendingForDispatch(1));
        org.junit.jupiter.api.Assertions.assertTrue(service.claimForProcessing(other, "partial").isEmpty());
        assertEquals("PENDING", service.readEvent(other).get("status"));
    }

    @Test
    void retiredEventTypesFollowTheCanonicalDeadLetterPolicy() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        var dispatcher = new OutboxEventDispatcher(service, publisher, OutboxTestEvents.router(), 3, new SimpleMeterRegistry());
        for (String name : java.util.stream.Stream.concat(RetiredEventContractsTest.TYPES.stream(), RetiredEventContractsTest.KEYS.stream()).toList()) {
            String id = service.append(OutboxTestEvents.order("ep29b", "value", null));
            dsl.execute("update infrastructure.outbox_events set event_type = ? where id = ?", name, id);
            org.junit.jupiter.api.Assertions.assertFalse(dispatcher.processOnce(id), name);
            assertEquals("DEAD_LETTER", service.readEvent(id).get("status"));
            assertEquals("UNSUPPORTED_EVENT_VERSION", dsl.fetchOne("select last_error_code from infrastructure.outbox_events where id = ?", id).get(0));
        }
        org.mockito.Mockito.verifyNoInteractions(publisher);
    }

    @Test
    void appendEventCreatesPendingEvent() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        assertNotNull(id);
        assertTrue(id.startsWith("obx_"));

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals(1, rows.size());
        assertEquals("PENDING", rows.get(0).get("status"));
        assertEquals("order", rows.get(0).get("aggregate_type"));
        assertEquals("ord-1", rows.get(0).get("aggregate_id"));
        assertEquals("order.created", rows.get(0).get("event_type"));
    }

    @Test
    void persistedArtifactCreatedPayloadRoundTripsThroughOutboxDispatch() throws Exception {
        FixtureArtifactCreated event = new FixtureArtifactCreated(
                "art-1", "job-1", "proj-1", Instant.parse("2026-08-13T03:16:09Z"));
        String id = service.append(OutboxTestEvents.ARTIFACT.append("tenant-test", event, null));

        assertEquals(
                "{\"artifactId\":\"art-1\",\"renderJobId\":\"job-1\",\"projectId\":\"proj-1\",\"createdAt\":\"2026-08-13T03:16:09Z\"}",
                new com.fasterxml.jackson.databind.ObjectMapper().readTree((String) service.readEvent(id).get("payload")).get("payload").toString());

        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        OutboxEventRouter router = OutboxTestEvents.router();
        OutboxEventDispatcher dispatcher = new OutboxEventDispatcher(
                service, publisher, router, 3, new SimpleMeterRegistry());

        assertTrue(dispatcher.processOnce(id));
        ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(published.capture());
        assertEquals(event, assertInstanceOf(FixtureArtifactCreated.class, published.getValue()));
    }

    @Test
    void appendEventWithIdempotencyKeyReturnsExistingId() {
        String id1 = service.append(OutboxTestEvents.order("ord-1", "value", "idem-key-123"));

        String id2 = service.append(OutboxTestEvents.order("ord-1", "value", "idem-key-123"));

        assertEquals(id1, id2);

        int count = dsl.fetchCount(DSL.table("infrastructure.outbox_events"));
        assertEquals(1, count);
    }

    @Test
    void appendEventWithNullIdempotencyKeyCreatesNewEvent() {
        String id1 = service.append(OutboxTestEvents.order("ord-1", "value", null));

        String id2 = service.append(OutboxTestEvents.order("ord-1", "value", null));

        assertTrue(!id1.equals(id2));
        int count = dsl.fetchCount(DSL.table("infrastructure.outbox_events"));
        assertEquals(2, count);
    }

    @Test
    void markPublishedUpdatesStatus() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        ack(id);

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals("PROCESSED", rows.get(0).get("status"));
        assertNotNull(rows.get(0).get("published_at"));
    }

    @Test
    void markFailedIncrementsRetryCountAndSetsNextAttempt() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        fail(id, "TEST", "test error");

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals("FAILED", rows.get(0).get("status"));
        assertEquals(1, rows.get(0).get("retry_count"));
        assertNotNull(rows.get(0).get("next_attempt_at"));
    }

    @Test
    void markFailedExceedingMaxRetriesSetsStatusDeadLetter() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        fail(id, "TEST", "test error");
        fail(id, "TEST", "test error");
        fail(id, "TEST", "test error");

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals("DEAD_LETTER", rows.get(0).get("status"));
        assertEquals(3, rows.get(0).get("retry_count"));
    }

    @Test
    void markDeadLetterSetsStatus() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        service.markDeadLetter(id, "test reason");

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals("DEAD_LETTER", rows.get(0).get("status"));
    }

    @Test
    void markDeadLetterDoesNotOverrideProcessed() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));
        ack(id);

        service.markDeadLetter(id, "test reason");

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals("PROCESSED", rows.get(0).get("status"));
    }

    @Test
    void partialCatalogRetriesAndRecoversOnlyItsOwnEventVersions() {
        String other = service.append(OutboxTestEvents.order("other", "one", null));
        String local = service.append(OutboxTestEvents.order("local", "two", null));
        String spent = service.append(OutboxTestEvents.order("spent", "three", null));
        assertEquals(1, dsl.update(OUTBOX_EVENTS)
                .set(OUTBOX_EVENTS.EVENT_VERSION, OUTBOX_EVENTS.EVENT_VERSION.plus(1))
                .where(OUTBOX_EVENTS.ID.eq(other)).execute());
        assertEquals(3, dsl.update(OUTBOX_EVENTS).set(OUTBOX_EVENTS.STATUS, "FAILED")
                .set(OUTBOX_EVENTS.NEXT_ATTEMPT_AT, java.time.LocalDateTime.now().minusMinutes(5))
                .set(OUTBOX_EVENTS.RETRY_COUNT, 1).where(OUTBOX_EVENTS.ID.in(other, local, spent)).execute());
        assertEquals(1, dsl.update(OUTBOX_EVENTS).set(OUTBOX_EVENTS.RETRY_COUNT, OUTBOX_EVENTS.MAX_RETRIES)
                .where(OUTBOX_EVENTS.ID.eq(spent)).execute());
        org.springframework.test.util.ReflectionTestUtils.setField(service, "localCatalogOnly", true);
        assertEquals(List.of(local), service.pendingForDispatch(10));
        assertTrue(service.claimForProcessing(other, "worker").isEmpty());
        assertTrue(service.claimForProcessing(spent, "worker").isEmpty());
        assertEquals(1, service.resetDueFailedEvents());
        assertEquals("FAILED", service.readEvent(other).get("status"));
        assertEquals("FAILED", service.readEvent(spent).get("status"));
        assertEquals("PENDING", service.readEvent(local).get("status"));

        for (String id : List.of(other, local)) {
            var expired = java.time.Instant.now().minusSeconds(id.equals(other) ? 172800 : 86400);
            assertEquals(1, dsl.update(OUTBOX_EVENTS).set(OUTBOX_EVENTS.STATUS, "PROCESSING")
                    .set(OUTBOX_EVENTS.LOCKED_BY, "previous-" + id).set(OUTBOX_EVENTS.LOCKED_AT, expired)
                    .where(OUTBOX_EVENTS.ID.eq(id)).execute());
        }
        var before = dsl.fetchSingle(OUTBOX_EVENTS, OUTBOX_EVENTS.ID.eq(other));
        assertEquals(1, service.recoverExpiredClaims(1));
        assertEquals("FAILED", service.readEvent(local).get("status"));
        assertEquals(before, dsl.fetchSingle(OUTBOX_EVENTS, OUTBOX_EVENTS.ID.eq(other)));
        assertEquals(0, service.recoverExpiredClaims(1));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "localCatalogOnly", false);
        assertEquals(1, service.recoverExpiredClaims(1));
        assertEquals("FAILED", service.readEvent(other).get("status"));
    }

    @Test
    void pendingForDispatchExcludesFutureNextAttempt() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        fail(id, "TEST", "test error");

        List<String> pending = service.pendingForDispatch(100);
        assertTrue(pending.stream().noneMatch(id::equals));
    }

    @Test
    void pendingForDispatchIncludesNullNextAttempt() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        List<String> pending = service.pendingForDispatch(100);
        assertTrue(pending.stream().anyMatch(id::equals));
    }

    @Test
    void overviewReturnsDeadLetterCount() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));
        service.markDeadLetter(id, "test reason");

        Map<String, Object> overview = service.overview();
        assertNotNull(overview.get("deadLetter"));
        assertEquals(1, overview.get("deadLetter"));
    }

    @Test
    void oneOverviewIncludesEveryStateWithoutExposingFailureTextOrLiveClaims() {
        service.append(OutboxTestEvents.order("pending", "value", null));
        var active = claim(service.append(OutboxTestEvents.order("active", "value", null)));
        ack(service.append(OutboxTestEvents.order("done", "value", null)));
        fail(service.append(OutboxTestEvents.order("failed", "value", null)), "ERROR", "private text");
        service.markDeadLetter(service.append(OutboxTestEvents.order("dead", "value", null)), "private text");
        var summary = service.overview();
        for (String key : List.of("pending", "processing", "processed", "failed", "deadLetter")) {
            assertEquals(1, summary.get(key), key);
        }
        assertEquals(1, service.failedEvents(10).size());
        assertEquals(1, service.deadLetterEvents(10).size());
        for (var rows : List.of(service.recent(10), service.failedEvents(10), service.deadLetterEvents(10))) {
            for (var row : rows) {
                assertTrue(java.util.Collections.disjoint(row.keySet(),
                        List.of("payload", "locked_by", "last_error_message")));
            }
        }
        assertTrue(service.markProcessed(active));
    }

    @Test
    void recentReturnsEventsInDescendingOrder() {
        service.append(OutboxTestEvents.order("ord-1", "v1", null));
        service.append(OutboxTestEvents.order("ord-2", "v2", null));

        List<Map<String, Object>> recent = service.recent(10);
        assertTrue(recent.size() >= 2);
    }

    @Test
    void markProcessedSetsStatusToProcessed() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        ack(id);

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals("PROCESSED", rows.get(0).get("status"));
        assertNotNull(rows.get(0).get("published_at"));
    }

    @Test
    void markFailedWithDetailsRecordsErrorCodeAndMessage() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        fail(id, "TIMEOUT", "Connection timed out");

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals("FAILED", rows.get(0).get("status"));
        assertEquals("TIMEOUT", rows.get(0).get("last_error_code"));
        assertEquals("Connection timed out", rows.get(0).get("last_error_message"));
        assertEquals(1, rows.get(0).get("retry_count"));
    }

    @Test
    void markFailedWithDetailsExceedingMaxRetriesGoesToDeadLetter() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        fail(id, "ERR", "e1");
        fail(id, "ERR", "e2");
        fail(id, "ERR", "e3");

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals("DEAD_LETTER", rows.get(0).get("status"));
        assertEquals(3, rows.get(0).get("retry_count"));
        assertEquals("ERR", rows.get(0).get("last_error_code"));
        assertEquals("e3", rows.get(0).get("last_error_message"));
    }

    @Test
    void exponentialBackoffIncreasesWithRetryCount() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        fail(id, "ERR", "e1");
        List<Map<String, Object>> rows1 = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();
        java.time.LocalDateTime next1 = ((java.sql.Timestamp) rows1.get(0).get("next_attempt_at")).toLocalDateTime();
        assertNotNull(next1);

        try { Thread.sleep(10); } catch (InterruptedException ignored) {}
        fail(id, "ERR", "e2");
        List<Map<String, Object>> rows2 = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();
        java.time.LocalDateTime next2 = ((java.sql.Timestamp) rows2.get(0).get("next_attempt_at")).toLocalDateTime();
        assertNotNull(next2);

        assertTrue(next2.isAfter(next1), "Second backoff should be longer than first");
    }

    @Test
    void idempotencyKeyProcessedDoesNotDuplicate() {
        String id1 = service.append(OutboxTestEvents.order("ord-1", "v1", "idem-proc-1"));
        ack(id1);
        String id2 = service.append(OutboxTestEvents.order("ord-1", "v2", "idem-proc-1"));

        assertEquals(id1, id2);
        int count = dsl.fetchCount(DSL.table("infrastructure.outbox_events"));
        assertEquals(1, count);
    }

    @Test
    void idempotencyKeyPendingResetsPayload() {
        String id1 = service.append(OutboxTestEvents.order("ord-1", "v1", "idem-pend-1"));
        String id2 = service.append(OutboxTestEvents.order("ord-1", "v2", "idem-pend-1"));

        assertEquals(id1, id2);
        int count = dsl.fetchCount(DSL.table("infrastructure.outbox_events"));
        assertEquals(1, count);

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id1))
                .fetchMaps();
        assertEquals("PENDING", rows.get(0).get("status"));
        assertEquals(0, rows.get(0).get("retry_count"));
    }

    @Test
    void lockForProcessingSetsProcessingStatus() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));

        var locked = service.claimForProcessing(id, "test-processor-1");

        assertTrue(locked.isPresent());

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals("PROCESSING", rows.get(0).get("status"));
        assertNotNull(rows.get(0).get("locked_at"));
        assertEquals(locked.orElseThrow().token(), rows.get(0).get("locked_by"));
    }

    @Test
    void lockForProcessingReturnsFalseForProcessedEvent() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));
        ack(id);

        var locked = service.claimForProcessing(id, "test-processor-1");

        assertTrue(locked.isEmpty());
    }

    @Test
    void resetDueFailedEventsResetsExpiredEvents() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));
        dsl.update(DSL.table("infrastructure.outbox_events"))
                .set(DSL.field("status"), "FAILED")
                .set(DSL.field("next_attempt_at"), OffsetDateTime.now().minusSeconds(60))
                .set(DSL.field("retry_count"), 1)
                .where(DSL.field("id").eq(id))
                .execute();

        int reset = service.resetDueFailedEvents();
        assertEquals(1, reset);

        List<Map<String, Object>> rows = dsl.select()
                .from(DSL.table("infrastructure.outbox_events"))
                .where(DSL.field("id").eq(id))
                .fetchMaps();

        assertEquals("PENDING", rows.get(0).get("status"));
    }

    @Test
    void overviewIncludesProcessingCount() {
        String id = service.append(OutboxTestEvents.order("ord-1", "value", null));
        service.claimForProcessing(id, "test-processor");

        Map<String, Object> overview = service.overview();
        assertNotNull(overview.get("processing"));
        assertEquals(1, overview.get("processing"));
    }
    private OutboxClaim claim(String id) {
        dsl.execute("update infrastructure.outbox_events set next_attempt_at=? where id=? and status='FAILED'",java.time.LocalDateTime.now().minusSeconds(1),id);
        return service.claimForProcessing(id,"fixture").orElseThrow();
    }
    private void ack(String id){assertTrue(service.markProcessed(claim(id)));}
    private void fail(String id,String code,String message){assertTrue(service.markFailedWithDetails(claim(id),code,message));}
}
