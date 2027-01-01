package com.example.platform.notification.app;

import com.example.platform.shared.test.PostgresTestContainerSupport;

import static org.jooq.impl.DSL.table;
import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.notification.api.ingress.NotificationInboundEvent;
import com.example.platform.render.api.event.RenderJobCreatedEvent;
import java.util.List;
import java.util.Map;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NotificationEventHandlerTest extends PostgresTestContainerSupport {


    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private NotificationEventHandler handler;

    @BeforeAll
    static void setUpDatabase() {
        com.example.platform.shared.test.TestDatabaseSchema.migrateApplication();
        dataSource = createDataSource();
        dsl = DSL.using(dataSource, org.jooq.SQLDialect.POSTGRES);
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() {
        dsl.execute("truncate table notification.notification_delivery, notification.notification_delivery_record, notification.notification_event");

        handler = new NotificationEventHandler(dsl);
    }

    private void noDelivery() {
        var row = dsl.fetchSingle("select channel, provider_code, status, attempt_count, request_payload, response_payload "
                + "from notification.notification_delivery");
        assertEquals("NONE", row.get("channel"));
        assertEquals("NONE", row.get("provider_code"));
        assertEquals("UNAVAILABLE", row.get("status"));
        assertEquals(0, row.get("attempt_count"));
        assertNull(row.get("request_payload"));
        assertEquals("NO_TRUSTED_RECIPIENT", row.get("response_payload"));
    }

    @Test
    void handlePersistsEventAndRefusesUnaddressedDelivery() {
        NotificationInboundEvent event = new NotificationInboundEvent(
                "render.job.created", "rj-123",
                Map.of("renderJobId", "rj-123", "projectId", "proj-1"));

        durable(() -> handler.handle(event));

        List<Map<String, Object>> events = dsl.select()
                .from(table("notification.notification_event"))
                .fetchMaps();
        assertEquals(1, events.size());
        assertEquals("render.job.created", events.get(0).get("event_type"));
        assertEquals("rj-123", events.get(0).get("subject_id"));

        noDelivery();
    }

    @Test
    void templateFieldsCannotSupplyRoutingAuthority() {
        var event = new NotificationInboundEvent("render.job.finished", "rj-456",
                Map.of("userId", "owner", "subscriberId", "owner", "workspaceId", "other",
                        "tenantId", "foreign", "novuWorkflowId", "workflow", "channel", "EMAIL"));
        durable(() -> handler.handle(event));
        noDelivery();
        assertEquals("notification-test", dsl.fetchValue("select event_tenant from notification.notification_delivery"));
    }

    @Test
    void onRenderJobCreatedConvertsEventAndHandles() {
        RenderJobCreatedEvent event = new RenderJobCreatedEvent("rj-789", "proj-1", "snap-1", "social_1080p", com.example.platform.render.api.request.RenderInitiator.restore(com.example.platform.shared.authorization.ActorType.SYSTEM,"event-test","tenant-test"), java.time.Instant.now());

        handler.onRenderJobCreated(event);

        List<Map<String, Object>> events = dsl.select()
                .from(table("notification.notification_event"))
                .fetchMaps();
        assertEquals(1, events.size());
        assertEquals("render.job.created", events.get(0).get("event_type"));
        assertEquals("rj-789", events.get(0).get("subject_id"));
        noDelivery();
    }

    @Test
    void aUserShapedResourceNameCannotBecomeASubscriber() {
        durable(() -> handler.handle(new NotificationInboundEvent("test.event", "user-1", Map.of("title","user-1"))));
        noDelivery();
    }

    @Test
    void replayAfterRestartKeepsTheSameRefusal() {
        var event = new NotificationInboundEvent("test.event", "sub-1", Map.of());
        durable(() -> handler.handle(event));
        var id = dsl.fetchValue("select id from notification.notification_delivery");
        durable(() -> new NotificationEventHandler(dsl).handle(event));
        assertEquals(1, dsl.fetchCount(table("notification.notification_event")));
        noDelivery();
        assertEquals(id, dsl.fetchValue("select id from notification.notification_delivery"));
    }

    @Test
    void priorIdentityCannotBeReusedForAnotherSubject() {
        var event = new NotificationInboundEvent("render.job.created", "first", Map.of());
        durable(() -> handler.handle(event));
        int before = dsl.fetchCount(table("notification.notification_delivery"));
        durable(() -> handler.handle(event));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> durable(() -> handler.handle(new NotificationInboundEvent("render.job.created", "second", Map.of()))));
        assertEquals(before, dsl.fetchCount(table("notification.notification_delivery")));
    }

    private void durable(Runnable listener) {
        com.example.platform.shared.web.TenantContext.set("notification-test");
        try {com.example.platform.outbox.api.event.OutboxDeliveryContext.run(
                new com.example.platform.outbox.api.event.OutboxDeliveryContext.Delivery("fixture-durable-event","notification-test"),listener);}
        finally{com.example.platform.shared.web.TenantContext.clear();}
    }
}
