package com.example.platform.notification.app;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.TenantContext;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.notification.app.NotificationQueryService.SentNotification;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NotificationDeliveryRepositoryTest extends PostgresTestContainerSupport {

    private static final AtomicInteger COUNTER = new AtomicInteger(0);

    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private NotificationDeliveryRepository repository;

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
        dsl.execute("delete from notification.notification_record where provider_code='mock-notification'");
        dsl.execute("delete from notification.notification_event where id in ('evt_1','evt_2')");
        repository = new NotificationDeliveryRepository(dsl);
    }

    @Test
    void onlyOneVerifiedTenantBindingCanSelectAProvider() {
        var service = new NotificationChannelBindingService(dsl, null, null);
        try {
            TenantContext.set("tenant-a");
            dsl.execute("insert into notification.notification_channel_binding "
                    + "(id,tenant_id,workspace_id,user_id,channel_type,verified,verification_status,enabled,provider,created_at,updated_at) "
                    + "values ('binding-a','tenant-a',null,'recipient','EMAIL',true,'VERIFIED',true,'bound',now(),now()),"
                    + "('binding-b','tenant-b',null,'recipient','EMAIL',true,'VERIFIED',true,'foreign',now(),now()),"
                    + "('binding-c','tenant-a','scoped','recipient','EMAIL',true,'VERIFIED',true,'workspace',now(),now()),"
                    + "('binding-d','tenant-a',null,'recipient','EMAIL',false,'PENDING',true,'other',now(),now())");
            assertTrue(service.verifiedProvider("recipient", "EMAIL").isEmpty(), "No verification time");
            dsl.execute("update notification.notification_channel_binding set last_verified_at=now() where verified=true");
            assertEquals("bound", service.verifiedProvider("recipient", "EMAIL").orElseThrow());
            assertTrue(service.verifiedProvider("other", "EMAIL").isEmpty());
            assertTrue(service.verifiedProvider("recipient", "SMS").isEmpty());
            dsl.execute("update notification.notification_channel_binding set verified=true,verification_status='VERIFIED',last_verified_at=now() where id='binding-d'");
            assertTrue(service.verifiedProvider("recipient", "EMAIL").isEmpty());
            dsl.execute("update notification.notification_channel_binding set enabled=false where id='binding-d'");
            assertEquals("bound", service.verifiedProvider("recipient", "EMAIL").orElseThrow());
            TenantContext.clear();
            assertThrows(com.example.platform.shared.web.PlatformException.class,
                    () -> service.verifiedProvider("recipient", "EMAIL"));
        } finally {
            TenantContext.clear();
            dsl.execute("delete from notification.notification_channel_binding where id in ('binding-a','binding-b','binding-c','binding-d')");
        }
    }

    @Test
    void onlyHistoricalSimulationsWithAnOwnedEventAreVisible() {
        for (String id : List.of("evt_1", "evt_2", "orphan")) {
            repository.recordDelivery(new SentNotification(id, "MOCK", "S", "B", Instant.now()));
        }
        dsl.execute("insert into notification.notification_event(id,event_type,subject_id,payload,created_at,event_tenant,event_scope) "
                + "values ('evt_1','history','one','{}',now(),'first','TENANT'),"
                + "('evt_2','history','two','{}',now(),'second','TENANT')");
        var query = new NotificationQueryService(dsl);
        try {
            TenantContext.set("first");
            assertEquals(List.of("evt_1"), query.recentMockDeliveries().stream().map(SentNotification::eventId).toList());
            TenantContext.set("second");
            assertEquals(List.of("evt_2"), query.recentMockDeliveries().stream().map(SentNotification::eventId).toList());
            TenantContext.clear();
            assertThrows(com.example.platform.shared.web.PlatformException.class, query::recentMockDeliveries);
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void recordDeliveryPersistsNotification() {
        SentNotification sent = new SentNotification("evt_1", "MOCK", "Test Subject", "Test Body", Instant.now());
        String id = repository.recordDelivery(sent);

        assertNotNull(id);
        assertTrue(id.startsWith("ndr_"));

        List<SentNotification> recent = repository.recentDeliveries(10);
        assertEquals(1, recent.size());
        assertEquals("evt_1", recent.get(0).eventId());
        assertEquals("MOCK", recent.get(0).channel());
        assertEquals("Test Subject", recent.get(0).subject());
    }

    @Test
    void recentDeliveriesRespectsLimit() {
        repository.recordDelivery(new SentNotification("evt_1", "MOCK", "S1", "B1", Instant.now()));
        repository.recordDelivery(new SentNotification("evt_2", "MOCK", "S2", "B2", Instant.now()));
        repository.recordDelivery(new SentNotification("evt_3", "MOCK", "S3", "B3", Instant.now()));

        List<SentNotification> recent = repository.recentDeliveries(2);
        assertEquals(2, recent.size());
    }

    @Test
    void recentDeliveriesReturnsEmptyWhenNone() {
        List<SentNotification> recent = repository.recentDeliveries(10);
        assertTrue(recent.isEmpty());
    }
}
