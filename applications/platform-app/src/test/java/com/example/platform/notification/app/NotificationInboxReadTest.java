package com.example.platform.notification.app;

import com.example.platform.notification.api.NotificationController;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.shared.web.PlatformException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.*;

class NotificationInboxReadTest extends PostgresTestContainerSupport {
    @Test
    void firstReadReturnsTheStoredUtcInstantAndCannotBeOverwritten() throws Exception {
        var bootstrap = new DriverManagerDataSource(jdbcUrl(), username(), password());
        bootstrap.setDriverClassName(driverClassName());
        Flyway.configure().dataSource(bootstrap).locations("classpath:db/migration")
                .schemas("public").defaultSchema("public").createSchemas(true).load().migrate();
        var source = createDataSource();
        try {
            TenantContext.set("tenant");
            var db = DSL.using(source, SQLDialect.POSTGRES);
            var service = new NotificationInboxService(db);
            var controller = new NotificationController(null, null, null, null, null, null, service, null);
            var request = new MockHttpServletRequest();
            request.setAttribute("jwt.subject", "owner");
            assertEquals(404, controller.markInboxRead(request, "absent").getStatusCode().value());
            var start = Instant.now();
            var item = service.createInboxItem("owner", "event", "INFO", "title", "text", null, null, null, null);
            assertFalse(item.createdAt().toInstant().isBefore(start.truncatedTo(java.time.temporal.ChronoUnit.MICROS)));
            assertFalse(item.createdAt().toInstant().isAfter(Instant.now()));
            assertTrue(service.markAsRead(item.id(), "other").isEmpty());
            assertFalse(service.listUserInbox("owner", 1).getFirst().read());
            TenantContext.set("other-tenant");
            assertTrue(service.listUserInbox("owner", 1).isEmpty());
            assertTrue(service.markAsRead(item.id(), "owner").isEmpty());
            assertEquals(0, service.getUnreadCount("owner"));
            service.markAllAsRead("owner");
            TenantContext.set("tenant");
            assertEquals(1, service.getUnreadCount("owner"));
            var gate = new CyclicBarrier(2);
            var lower = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var left = pool.submit(() -> {
                    TenantContext.set("tenant");
                    try {
                        gate.await();
                        return service.markAsRead(item.id(), "owner").orElseThrow();
                    } finally {
                        TenantContext.clear();
                    }
                });
                gate.await();
                var first = service.markAsRead(item.id(), "owner").orElseThrow();
                assertEquals(first, left.get());
                assertTrue(first.read());
                assertEquals(ZoneOffset.UTC, first.readAt().getOffset());
                assertFalse(first.readAt().toInstant().isBefore(lower));
                assertFalse(first.readAt().toInstant().isAfter(Instant.now()));
                assertEquals(first, service.listUserInbox("owner", 1).getFirst());
                assertEquals(first, service.markAsRead(item.id(), "owner").orElseThrow());
                assertEquals(200, controller.markInboxRead(request, item.id()).getStatusCode().value());
            }
        } finally {
            TenantContext.clear();
            closeDataSource(source);
        }
    }

    @Test
    void scopeFollowsTheTrustedEventAndNotActorOrPayload() {
        var bootstrap = new DriverManagerDataSource(jdbcUrl(), username(), password());
        bootstrap.setDriverClassName(driverClassName());
        Flyway.configure().dataSource(bootstrap).locations("classpath:db/migration")
                .schemas("public").defaultSchema("public").createSchemas(true).load().migrate();
        var source = createDataSource();
        try {
            var db = DSL.using(source, SQLDialect.POSTGRES);
            var audit = new com.example.platform.audit.app.AuditService(db, null);
            var query = new NotificationQueryService(db);
            var handler = new NotificationEventHandler(db);
            TenantContext.clear();
            audit.record("SYSTEM", "beta", "system", "sample", "one", null);
            for (String id : java.util.List.of("alpha-1", "alpha-2", "beta-1")) {
                var tenant = id.split("-")[0];
                TenantContext.set(tenant);
                var payload = java.util.Map.<String,Object>of("targetTenantId", "beta", "tenantId", "beta");
                audit.record("USER", "beta", id, "sample", "one", payload);
                com.example.platform.outbox.api.event.OutboxDeliveryContext.run(
                        new com.example.platform.outbox.api.event.OutboxDeliveryContext.Delivery(id, tenant),
                        () -> handler.handle(new com.example.platform.notification.api.ingress.NotificationInboundEvent(
                                "render.job.created", id, payload)));
            }
            TenantContext.set("alpha");
            assertEquals(2, audit.findByResource("sample", "one").size());
            var rows = query.listDeliveries();
            assertEquals(2, rows.size());
            assertTrue(rows.stream().allMatch(row -> "UNAVAILABLE".equals(row.get("status"))
                    && Integer.valueOf(0).equals(row.get("attempt_count"))
                    && "NO_TRUSTED_RECIPIENT".equals(row.get("response_payload"))));
            var event = (String) rows.getFirst().get("event_id");
            assertEquals(java.util.List.of(rows.getFirst()), query.forEvent(event));
            var port = new com.example.platform.audit.app.AuditPortAdapter(audit,
                    () -> new com.example.platform.observability.context.ObservationContext.Snapshot(null, null, "owner"));
            var bindings = new NotificationChannelBindingService(db, port,
                    new com.example.platform.notification.infrastructure.WebhookUrlValidator(
                            java.util.List.of(), java.util.List.of()));
            var controller = new NotificationController(null, query, null, bindings, null, null, null, null);
            assertEquals(409, assertThrows(PlatformException.class,
                    () -> controller.retry("alpha", event)).getErrorCode().status());
            assertEquals(409, assertThrows(PlatformException.class,
                    () -> controller.adminRetryDelivery("never-queued")).getErrorCode().status());
            var request = new MockHttpServletRequest();
            String binding = bindings.createBinding("owner", "EMAIL", "owner@example.com").bindingId();
            assertEquals(401, assertThrows(PlatformException.class,
                    () -> controller.verifyChannelBinding(request, binding)).getErrorCode().status());
            request.setAttribute("jwt.subject", "owner");
            assertEquals(409, assertThrows(PlatformException.class,
                    () -> controller.verifyChannelBinding(request, binding)).getErrorCode().status());
            assertFalse(bindings.findBinding(binding, "owner").orElseThrow().verified());
            assertEquals(1, db.execute("UPDATE notification.notification_channel_binding "
                    + "SET verified=true, verification_status='VERIFIED', last_verified_at=now() WHERE id=?", binding));
            var verified = bindings.findBinding(binding, "owner").orElseThrow();
            assertEquals(true, controller.verifyChannelBinding(request, binding).get("verified"));
            assertEquals(409, assertThrows(PlatformException.class,
                    () -> controller.testChannelBinding(request, binding)).getErrorCode().status());
            assertEquals(verified, bindings.findBinding(binding, "owner").orElseThrow());
            request.setAttribute("jwt.subject", "different");
            assertThrows(PlatformException.class, () -> controller.testChannelBinding(request, binding));
            assertEquals(rows, query.listDeliveries());
            TenantContext.set("beta");
            assertEquals(1, audit.findByResource("sample", "one").size());
            assertEquals(1, query.listDeliveries().size());
            assertThrows(com.example.platform.shared.web.PlatformException.class, () -> query.forEvent(event));
            TenantContext.clear();
            assertTrue(audit.recent(10).isEmpty());
        } finally {
            TenantContext.clear();
            closeDataSource(source);
        }
    }
}
