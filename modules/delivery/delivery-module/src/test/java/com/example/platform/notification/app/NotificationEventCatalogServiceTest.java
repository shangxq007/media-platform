package com.example.platform.notification.app;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.notification.testsupport.NotificationTestSchemaFixture;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.notification.domain.NotificationEventDefinition;
import java.util.List;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NotificationEventCatalogServiceTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private NotificationEventCatalogService service;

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
        NotificationTestSchemaFixture.truncate(dsl);
        service = new NotificationEventCatalogService(dsl);
        service.init();
    }

    @Test
    void builtInEventsInitializedOnStartup() {
        List<NotificationEventDefinition> allEvents = service.listAllEvents();
        assertFalse(allEvents.isEmpty(), "Built-in events should be seeded on init");

        List<String> eventKeys = allEvents.stream().map(NotificationEventDefinition::eventKey).toList();
        for (String key : List.of("credits.low", "billing.invoice.generated", "billing.payment.failed")) {
            assertFalse(eventKeys.contains(key), key);
            assertTrue(service.findByKey(key).isEmpty(), key);
        }
        assertTrue(eventKeys.contains("quota.usage.warning"));
        assertTrue(eventKeys.contains("entitlement.revoked"));
        assertTrue(eventKeys.contains("render.job.completed"), "Should contain render.job.completed");
        assertTrue(eventKeys.contains("security.suspicious_activity"), "Should contain security.suspicious_activity");
        assertTrue(eventKeys.contains("system.announcement"), "Should contain system.announcement");
    }

    @Test
    void persistedSalesEventCannotReappearOrAuthorizeSubscriptions() {
        String key = "credits.low";
        var table = com.example.platform.typedschema.jooq.generated.notification.tables.NotificationEventDefinition
                .NOTIFICATION_EVENT_DEFINITION;
        assertEquals(1, dsl.update(table).set(table.EVENT_KEY, key)
                .where(table.EVENT_KEY.eq("quota.usage.warning")).execute());
        assertTrue(service.findByKey(key).isEmpty());
        assertFalse(service.isSubscribable(key));
        assertFalse(service.listAllEvents().stream().anyMatch(event -> key.equals(event.eventKey())));
        assertTrue(service.lockDefinitions(dsl, List.of(key)).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.update(key, service.getRequired("quota.exceeded")));
        assertEquals(1, dsl.fetchCount(table, table.EVENT_KEY.eq(key)));
    }

    @Test
    void userConfigurableEventsOnlyReturnsConfigurable() {
        List<NotificationEventDefinition> userEvents = service.listUserConfigurableEvents();
        assertFalse(userEvents.isEmpty(), "Should have user-configurable events");

        for (NotificationEventDefinition event : userEvents) {
            assertTrue(event.userConfigurable(),
                    "Event " + event.eventKey() + " should be user-configurable");
        }
    }

    @Test
    void systemOnlyEventsNotInUserConfigurableList() {
        List<NotificationEventDefinition> userEvents = service.listUserConfigurableEvents();
        List<String> userEventKeys = userEvents.stream().map(NotificationEventDefinition::eventKey).toList();

        assertFalse(userEventKeys.contains("system.announcement"),
                "SYSTEM_ONLY event should not appear in user-configurable list");
    }

    @Test
    void criticalEventsAreFlagged() {
        List<NotificationEventDefinition> allEvents = service.listAllEvents();

        List<NotificationEventDefinition> criticalEvents = allEvents.stream()
                .filter(NotificationEventDefinition::critical)
                .toList();

        assertFalse(criticalEvents.isEmpty(), "Should have at least one critical event");

        List<String> criticalKeys = criticalEvents.stream()
                .map(NotificationEventDefinition::eventKey).toList();
        assertTrue(criticalKeys.contains("security.suspicious_activity"),
                "security.suspicious_activity should be critical");
        assertTrue(criticalKeys.contains("quota.exceeded"),
                "quota.exceeded should be critical");
    }

    @Test
    void adminControlledEventsNotUserConfigurable() {
        List<NotificationEventDefinition> userEvents = service.listUserConfigurableEvents();
        List<String> userEventKeys = userEvents.stream().map(NotificationEventDefinition::eventKey).toList();

        assertFalse(userEventKeys.contains("render.job.requires_review"),
                "ADMIN_CONTROLLED event should not be user-configurable");
        assertTrue(service.findByKey("provider.health.degraded").isEmpty(),
                "Retired provider event must not be advertised as an available notification");
    }

    @Test
    void listAllEventsIncludesAllVisibilities() {
        List<NotificationEventDefinition> allEvents = service.listAllEvents();
        List<String> allKeys = allEvents.stream().map(NotificationEventDefinition::eventKey).toList();

        assertTrue(allKeys.contains("system.announcement"),
                "Admin list should include SYSTEM_ONLY events");
        assertTrue(allKeys.contains("render.job.completed"),
                "Admin list should include USER_CONFIGURABLE events");
        assertTrue(allKeys.contains("security.suspicious_activity"),
                "Admin list should include CRITICAL events");
    }

    @Test
    void findByKeyReturnsEvent() {
        var result = service.findByKey("render.job.completed");
        assertTrue(result.isPresent());
        assertEquals("Render Job Completed", result.get().name());
    }

    @Test
    void findByKeyReturnsEmptyForMissing() {
        var result = service.findByKey("nonexistent.event.key");
        assertTrue(result.isEmpty());
    }

    @Test
    void isSubscribableOnlyForConfigurableNonSystemOnly() {
        List<NotificationEventDefinition> allEvents = service.listAllEvents();
        assertFalse(allEvents.isEmpty());

        List<NotificationEventDefinition> subscribable = allEvents.stream()
                .filter(e -> service.isSubscribable(e.eventKey()))
                .toList();

        for (NotificationEventDefinition event : subscribable) {
            assertTrue(event.userConfigurable(),
                    "Subscribable event " + event.eventKey() + " must be user-configurable");
            assertNotEquals("SYSTEM_ONLY", event.visibility(),
                    "Subscribable event " + event.eventKey() + " must not be SYSTEM_ONLY");
        }
    }

    @Test
    void isCriticalReturnsTrueForCriticalEvents() {
        List<NotificationEventDefinition> allEvents = service.listAllEvents();
        assertFalse(allEvents.isEmpty());

        assertTrue(service.isCritical("security.suspicious_activity"));
        assertTrue(service.isCritical("quota.exceeded"));
        assertFalse(service.isCritical("render.job.completed"));
    }

    @Test
    void getSupportedChannelsFallsBackToAllChannels() {
        assertEquals(1, dsl.execute("update notification.notification_event_definition "
                + "set supported_channels=null where event_key='render.job.completed'"));
        List<String> channels = service.getRequired("render.job.completed").supportedChannels();
        assertFalse(channels.isEmpty(), "Should return default channels when none specified");
        assertTrue(channels.contains("IN_APP"), "Default should include IN_APP");
        assertTrue(channels.contains("EMAIL"), "Default should include EMAIL");
    }

    @Test
    void initializationPreservesArchivedEntriesAndConflictingVisibilityCannotOfferASubscription() {
        String key = "render.job.completed";
        var original = service.getRequired(key);
        service.archive(key);
        var restarted = new NotificationEventCatalogService(dsl);
        restarted.init();
        assertTrue(restarted.getRequired(key).archived());
        assertFalse(restarted.isSubscribable(key));
        assertEquals(1, dsl.execute("update notification.notification_event_definition "
                + "set user_configurable=true where event_key='system.announcement'"));
        assertFalse(restarted.isSubscribable("system.announcement"));
        assertTrue(restarted.listUserConfigurableEvents().stream()
                .noneMatch(e -> e.eventKey().equals("system.announcement") || e.eventKey().equals(key)));
        var updated = restarted.update(key, original);
        assertTrue(updated.archived());
        assertEquals(restarted.getRequired(key), updated);
        assertEquals(original.createdAt(), updated.createdAt());
    }

    @Test
    void builtInEventsHaveCorrectChannelSupport() {
        List<NotificationEventDefinition> allEvents = service.listAllEvents();
        assertFalse(allEvents.isEmpty());

        for (NotificationEventDefinition event : allEvents) {
            assertNotNull(event.supportedChannels(), "Event " + event.eventKey() + " should have channels");
            assertFalse(event.supportedChannels().isEmpty(), "Event " + event.eventKey() + " should have at least one channel");
        }
    }

    @Test
    void nonCriticalEventsAreNotFlaggedAsCritical() {
        List<NotificationEventDefinition> allEvents = service.listAllEvents();
        List<NotificationEventDefinition> nonCritical = allEvents.stream()
                .filter(e -> !e.critical())
                .toList();

        assertFalse(nonCritical.isEmpty(), "Should have non-critical events");

        for (NotificationEventDefinition event : nonCritical) {
            assertFalse(event.critical(),
                    "Non-critical event " + event.eventKey() + " should not be flagged critical");
        }
    }
}
