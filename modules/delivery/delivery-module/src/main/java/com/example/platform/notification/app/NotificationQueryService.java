package com.example.platform.notification.app;

import static com.example.platform.typedschema.jooq.generated.notification.tables.NotificationDelivery.NOTIFICATION_DELIVERY;

import java.util.List;
import java.util.Map;
import org.jooq.DSLContext;
import org.springframework.stereotype.Service;

@Service
public class NotificationQueryService {
    private final DSLContext dsl;
    public NotificationQueryService(DSLContext dsl) { this.dsl = dsl; }

    /** Historical simulations only. An unscoped legacy row cannot establish visibility. */
    public record SentNotification(String eventId, String channel, String subject, String body, java.time.Instant sentAt) {}

    public List<SentNotification> recentMockDeliveries() {
        var tenant = com.example.platform.shared.web.TenantGuard.requireTenantId();
        var record = com.example.platform.typedschema.jooq.generated.notification.tables.NotificationRecord.NOTIFICATION_RECORD;
        var event = com.example.platform.typedschema.jooq.generated.notification.tables.NotificationEvent.NOTIFICATION_EVENT;
        return dsl.select(record.EVENT_ID, record.CHANNEL, record.SUBJECT, record.BODY, record.CREATED_AT)
                .from(record).join(event).on(record.EVENT_ID.eq(event.ID))
                .where(event.EVENT_TENANT.eq(tenant).and(event.EVENT_SCOPE.eq("TENANT")))
                .and(record.PROVIDER_CODE.eq("mock-notification")).and(record.STATUS.eq("SENT"))
                .orderBy(record.CREATED_AT.desc(), record.ID).limit(100)
                .fetch(r -> new SentNotification(r.value1(), r.value2(), r.value3(), r.value4(),
                        r.value5().toInstant(java.time.ZoneOffset.UTC)));
    }

    public List<Map<String, Object>> listDeliveries() {
        return deliveries(null);
    }

    public List<Map<String, Object>> forEvent(String eventId) {
        if (eventId == null || eventId.isBlank()) throw missing();
        var rows = deliveries(eventId);
        if (rows.isEmpty()) throw missing();
        return rows;
    }

    private static com.example.platform.shared.web.PlatformException missing() {
        return new com.example.platform.shared.web.PlatformException(
                com.example.platform.shared.web.CommonErrorCode.RESOURCE_NOT_FOUND);
    }

    private List<Map<String, Object>> deliveries(String eventId) {
        var tenant = com.example.platform.shared.web.TenantGuard.requireTenantId();
        var delivery = NOTIFICATION_DELIVERY;
        var condition = delivery.EVENT_TENANT.eq(tenant).and(delivery.EVENT_SCOPE.eq("TENANT"));
        if (eventId != null) condition = condition.and(delivery.EVENT_ID.eq(eventId));
        return dsl.select(delivery.ID, delivery.EVENT_ID, delivery.CHANNEL, delivery.PROVIDER_CODE,
                        delivery.STATUS, delivery.REQUEST_PAYLOAD, delivery.RESPONSE_PAYLOAD,
                        delivery.ATTEMPT_COUNT, delivery.CREATED_AT)
                .from(delivery).where(condition)
                .orderBy(delivery.CREATED_AT.desc(), delivery.ID).fetchMaps();
    }
}
