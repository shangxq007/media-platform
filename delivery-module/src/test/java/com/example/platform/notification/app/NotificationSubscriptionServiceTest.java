package com.example.platform.notification.app;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.notification.testsupport.NotificationTestSchemaFixture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.notification.domain.NotificationSubscription;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.Map;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NotificationSubscriptionServiceTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private NotificationSubscriptionService subscriptionService;
    private NotificationEventCatalogService catalogService;
    private AuditPort audit;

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

    @org.junit.jupiter.api.AfterEach
    void clearTestTenant() {
        com.example.platform.shared.web.TenantContext.clear();
    }

    @BeforeEach
    void setUp() {
        com.example.platform.shared.web.TenantContext.set("notification-test");
        NotificationTestSchemaFixture.truncate(dsl);

        catalogService = new NotificationEventCatalogService(dsl);
        catalogService.init();

        audit = mock(AuditPort.class);
        subscriptionService = new NotificationSubscriptionService(dsl, audit, catalogService);
    }

    @Test
    void canSubscribeToUserConfigurableEvent() {
        NotificationSubscription sub = subscriptionService.createSubscription(
                "user-1", "render.job.completed", true, List.of("IN_APP", "EMAIL"));

        assertNotNull(sub);
        assertEquals("user-1", sub.userId());
        assertEquals("render.job.completed", sub.eventKey());
        assertTrue(sub.enabled());
        verify(audit).record(eq("USER"), eq("NOTIFICATION_SUBSCRIPTION_CREATED"),
                eq("NOTIFICATION"), eq("SUBSCRIPTION"), anyString(), any(Map.class));
    }

    @Test
    void cannotSubscribeToNonConfigurableEvent() {
        PlatformException ex = assertThrows(PlatformException.class, () ->
                subscriptionService.createSubscription("user-1", "render.job.requires_review", true, List.of("EMAIL")));

        assertEquals("NOTIFICATION-400-001", ex.getErrorCode().code());
    }

    @Test
    void cannotSubscribeToSystemOnlyEvent() {
        PlatformException ex = assertThrows(PlatformException.class, () ->
                subscriptionService.createSubscription("user-1", "system.announcement", true, List.of("IN_APP")));

        assertEquals("NOTIFICATION-400-001", ex.getErrorCode().code());
    }

    @Test
    void criticalEventNotSubscribableByDefault() {
        PlatformException ex = assertThrows(PlatformException.class, () ->
                subscriptionService.createSubscription("user-1", "security.suspicious_activity", false, List.of("EMAIL")));

        assertEquals("NOTIFICATION-400-001", ex.getErrorCode().code());
    }

    @Test
    void cannotDisableCriticalEventViaDirectCreate() {
        PlatformException ex = assertThrows(PlatformException.class, () ->
                subscriptionService.createSubscription("user-1", "quota.exceeded", false, List.of("EMAIL")));

        assertEquals("NOTIFICATION-400-001", ex.getErrorCode().code());
    }

    @Test
    void listSubscribableEventsExcludesSystemOnly() {
        List<NotificationSubscription> subscribable = subscriptionService.listSubscribableEvents("user-1");
        assertFalse(subscribable.isEmpty());

        List<String> keys = subscribable.stream().map(NotificationSubscription::eventKey).toList();
        assertFalse(keys.contains("system.announcement"),
                "SYSTEM_ONLY events should not appear in subscribable list");
        assertFalse(keys.contains("render.job.requires_review"),
                "ADMIN_CONTROLLED events should not appear in subscribable list");
    }

    @Test
    void listSubscribableEventsIncludesUserConfigurable() {
        List<NotificationSubscription> subscribable = subscriptionService.listSubscribableEvents("user-1");
        List<String> keys = subscribable.stream().map(NotificationSubscription::eventKey).toList();

        assertTrue(keys.contains("render.job.completed"),
                "USER_CONFIGURABLE events should appear in subscribable list");
        assertTrue(keys.contains("render.job.failed"),
                "USER_CONFIGURABLE events should appear in subscribable list");
    }

    @Test
    void batchUpdatePartialFailureExplained() {
        subscriptionService.createSubscription("user-1", "render.job.completed", true, List.of("EMAIL"));

        List<Map<String, Object>> updates = List.of(
                Map.of("eventKey", "render.job.completed", "enabled", false),
                Map.of("eventKey", "system.announcement", "enabled", true)
        );

        PlatformException ex = assertThrows(PlatformException.class, () ->
                subscriptionService.batchUpdate("user-1", updates));

        assertEquals("NOTIFICATION-400-001", ex.getErrorCode().code());
        assertTrue(subscriptionService.findSubscription("user-1", "render.job.completed").orElseThrow().enabled());
        verify(audit, never()).record(eq("USER"), eq("NOTIFICATION_SUBSCRIPTION_UPDATED"),
                anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void auditFailureOnSecondChangeRollsBackWholeBatch() {
        doNothing().doThrow(new IllegalStateException("audit unavailable")).when(audit)
                .record(eq("USER"), eq("NOTIFICATION_SUBSCRIPTION_CREATED"),
                        anyString(), anyString(), anyString(), anyMap());
        var failure = assertThrows(IllegalStateException.class, () -> subscriptionService.batchUpdate("user-1", List.of(
                Map.of("eventKey", "render.job.completed", "enabled", true),
                Map.of("eventKey", "render.job.failed", "enabled", true))));
        assertEquals("audit unavailable", failure.getMessage());
        assertTrue(subscriptionService.listUserSubscriptions("user-1").isEmpty());
    }

    @Test
    void invalidFieldsCannotDisableAnEventOrCreateASubscription() {
        String key = "render.job.completed";
        for (Map<String, Object> request : List.<Map<String, Object>>of(Map.of("eventKey", key),
                Map.of("eventKey", key, "enabled", "true"),
                Map.of("eventKey", key, "enabled", false, "channels", List.of(1)),
                Map.of("eventKey", key, "enabled", false, "channels", List.of("OTHER")))) {
            var failure = assertThrows(PlatformException.class,
                    () -> subscriptionService.batchUpdate("user-1", List.of(request)));
            assertEquals(400, failure.getErrorCode().status());
        }
        assertTrue(subscriptionService.listUserSubscriptions("user-1").isEmpty());
        verifyNoInteractions(audit);
    }

    @Test
    void concurrentInitialSubscriptionsShareOneRowAndPreserveThePersistedDefaults() throws Exception {
        String key = "render.job.completed";
        var start = new CyclicBarrier(2);
        java.util.concurrent.Callable<NotificationSubscription> save = () -> {
            TenantContext.set("notification-test");
            try {
                start.await(5, TimeUnit.SECONDS);
                return subscriptionService.upsertSubscription("user-1", key, true, null);
            } finally {
                TenantContext.clear();
            }
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(save);
            var second = pool.submit(save);
            var a = first.get(10, TimeUnit.SECONDS);
            var b = second.get(10, TimeUnit.SECONDS);
            assertEquals(a.subscriptionId(), b.subscriptionId());
            assertEquals(List.of("IN_APP", "EMAIL"), a.channels());
            assertEquals(a.channels(), b.channels());
        }
        var rows = subscriptionService.listUserSubscriptions("user-1");
        assertEquals(1, rows.size());
        assertEquals(rows.getFirst(), subscriptionService.listSubscribableEvents("user-1").stream()
                .filter(s -> key.equals(s.eventKey())).findFirst().orElseThrow());
        verify(audit).record(eq("USER"), eq("NOTIFICATION_SUBSCRIPTION_CREATED"),
                anyString(), anyString(), eq(rows.getFirst().subscriptionId()), anyMap());
        assertEquals(409, assertThrows(PlatformException.class,
                () -> subscriptionService.createSubscription("user-1", key, true, null)).getErrorCode().status());
    }

    @Test
    void directUpdatesRespectLiveCriticalAndArchivedFlags() {
        String key = "render.job.completed";
        var old = subscriptionService.createSubscription("user-1", key, true, List.of("IN_APP"));
        assertEquals(1, dsl.execute("update notification.notification_event_definition set critical=true where event_key=?", key));
        assertEquals("NOTIFICATION-400-010", assertThrows(PlatformException.class,
                () -> subscriptionService.updateSubscription("user-1", key, false, null)).getErrorCode().code());
        catalogService.archive(key);
        assertEquals("NOTIFICATION-400-001", assertThrows(PlatformException.class,
                () -> subscriptionService.updateSubscription("user-1", key, true, List.of("EMAIL"))).getErrorCode().code());
        assertEquals(old, subscriptionService.findSubscription("user-1", key).orElseThrow());
    }

    @Test
    void batchUpdateSucceedsForAllValid() {
        List<Map<String, Object>> updates = List.of(
                Map.of("eventKey", "render.job.completed", "enabled", true),
                Map.of("eventKey", "render.job.failed", "enabled", false)
        );

        List<NotificationSubscription> results = subscriptionService.batchUpdate("user-1", updates);
        assertEquals(2, results.size());
        assertTrue(results.stream().anyMatch(s -> s.eventKey().equals("render.job.completed") && s.enabled()));
        assertTrue(results.stream().anyMatch(s -> s.eventKey().equals("render.job.failed") && !s.enabled()));
    }

    @Test
    void auditRecordGeneratedOnCreate() {
        subscriptionService.createSubscription("user-1", "render.job.completed", true, List.of("IN_APP"));

        verify(audit).record(
                eq("USER"),
                eq("NOTIFICATION_SUBSCRIPTION_CREATED"),
                eq("NOTIFICATION"),
                eq("SUBSCRIPTION"),
                anyString(),
                argThat((Map<String, Object> payload) ->
                        "user-1".equals(payload.get("userId"))
                                && "render.job.completed".equals(payload.get("eventKey"))
                                && Boolean.TRUE.equals(payload.get("enabled")))
        );
    }

    @Test
    void auditRecordGeneratedOnUpdate() {
        subscriptionService.createSubscription("user-1", "render.job.completed", true, List.of("IN_APP"));
        reset(audit);

        subscriptionService.updateSubscription("user-1", "render.job.completed", false, List.of("EMAIL"));

        verify(audit).record(
                eq("USER"),
                eq("NOTIFICATION_SUBSCRIPTION_UPDATED"),
                eq("NOTIFICATION"),
                eq("SUBSCRIPTION"),
                anyString(),
                argThat((Map<String, Object> payload) ->
                        "user-1".equals(payload.get("userId"))
                                && "render.job.completed".equals(payload.get("eventKey"))
                                && Boolean.FALSE.equals(payload.get("enabled")))
        );
    }

    @Test
    void listUserSubscriptionsReturnsOnlyOwn() {
        subscriptionService.createSubscription("user-1", "render.job.completed", true, List.of("EMAIL"));
        subscriptionService.createSubscription("user-2", "render.job.completed", true, List.of("SMS"));

        List<NotificationSubscription> user1Subs = subscriptionService.listUserSubscriptions("user-1");
        assertEquals(1, user1Subs.size());
        assertEquals("user-1", user1Subs.get(0).userId());
    }

    @Test
    void updateNonExistentSubscriptionThrows() {
        PlatformException ex = assertThrows(PlatformException.class, () ->
                subscriptionService.updateSubscription("user-1", "render.job.completed", true, List.of("EMAIL")));

        assertEquals("NOTIFICATION-404-002", ex.getErrorCode().code());
    }

    @Test
    void upsertCreatesWhenNotExists() {
        NotificationSubscription sub = subscriptionService.upsertSubscription(
                "user-1", "render.job.completed", true, List.of("EMAIL"));

        assertNotNull(sub);
        assertNotNull(sub.subscriptionId());
        assertTrue(sub.subscriptionId().startsWith("nsu"));
    }

    @Test
    void upsertUpdatesWhenExists() {
        subscriptionService.createSubscription("user-1", "render.job.completed", true, List.of("EMAIL"));

        NotificationSubscription updated = subscriptionService.upsertSubscription(
                "user-1", "render.job.completed", false, List.of("SMS"));

        assertFalse(updated.enabled());
        assertNotNull(updated.subscriptionId());
    }

    @Test
    void subscribableEventsDefaultEnabledMatchesDefinition() {
        List<NotificationSubscription> subscribable = subscriptionService.listSubscribableEvents("user-1");

        for (NotificationSubscription sub : subscribable) {
            assertEquals(true, sub.enabled(),
                    "Subscribable event " + sub.eventKey() + " should default to enabled");
        }
    }
}
