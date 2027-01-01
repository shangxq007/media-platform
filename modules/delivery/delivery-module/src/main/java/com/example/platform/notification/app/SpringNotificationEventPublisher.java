package com.example.platform.notification.app;

import static com.example.platform.typedschema.jooq.generated.notification.tables.NotificationDeliveryRecord.NOTIFICATION_DELIVERY_RECORD;
import static com.example.platform.typedschema.jooq.generated.notification.tables.NotificationEvent.NOTIFICATION_EVENT;

import com.example.platform.notification.domain.*;
import com.example.platform.notification.infrastructure.NotificationProviderRouter;
import com.example.platform.auditcontract.api.AuditPort;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class SpringNotificationEventPublisher {
    private static final Logger log = LoggerFactory.getLogger(SpringNotificationEventPublisher.class);

    private final DSLContext dsl;
    private final NotificationEventCatalogService catalogService;
    private final NotificationSubscriptionService subscriptionService;
    private final NotificationPreferenceService preferenceService;
    private final NotificationInboxService inboxService;
    private final NotificationProviderRouter providerRouter;
    private final NotificationRenderingService renderingService;
    private final AuditPort audit;

    public SpringNotificationEventPublisher(DSLContext dsl,
            NotificationEventCatalogService catalogService,
            NotificationSubscriptionService subscriptionService,
            NotificationPreferenceService preferenceService,
            NotificationInboxService inboxService,
            NotificationProviderRouter providerRouter,
            NotificationRenderingService renderingService,
            AuditPort audit) {
        this.dsl = dsl;
        this.catalogService = catalogService;
        this.subscriptionService = subscriptionService;
        this.preferenceService = preferenceService;
        this.inboxService = inboxService;
        this.providerRouter = providerRouter;
        this.renderingService = renderingService;
        this.audit = audit;
    }

    public void publishToUser(String userId, String eventKey, Map<String, Object> payload) {
        String tenantId = com.example.platform.shared.web.TenantGuard.requireTenantId();
        NotificationEventDefinition eventDef = catalogService.findByKey(eventKey).orElse(null);
        if (eventDef == null || eventDef.archived()) {
            log.warn("SpringNotificationEventPublisher: event definition not found for key={}", eventKey);
            return;
        }

        NotificationPreference preference = preferenceService.getPreferences(userId);
        if (!preference.globalEnabled() && !eventDef.critical()) {
            log.debug("SpringNotificationEventPublisher: notifications globally disabled for user={}", userId);
            return;
        }

        NotificationSubscription subscription = subscriptionService.findSubscription(userId, eventKey).orElse(null);
        boolean subscribed = subscription == null ? eventDef.defaultEnabled() : subscription.enabled();
        if (!subscribed && !eventDef.critical()) {
            log.debug("SpringNotificationEventPublisher: user={} not subscribed to event={}", userId, eventKey);
            return;
        }

        List<String> targetChannels;
        if (subscription != null && subscription.channels() != null && !subscription.channels().isEmpty()) {
            targetChannels = subscription.channels();
        } else {
            targetChannels = eventDef.supportedChannels();
        }

        List<String> effectiveChannels = targetChannels.stream()
                .filter(eventDef.supportedChannels()::contains)
                .distinct()
                .filter(ch -> {
                    Boolean channelOn = preference.channelEnabled().get(ch);
                    return channelOn == null || channelOn;
                })
                .filter(ch -> {
                    if (eventDef.critical()) return true;
                    Boolean eventOn = preference.eventEnabled().get(eventKey);
                    return eventOn == null || eventOn;
                })
                .toList();

        if (effectiveChannels.isEmpty()) {
            log.debug("SpringNotificationEventPublisher: no effective channels for user={}, event={}", userId, eventKey);
            return;
        }

        String eventId = ("nev_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        LocalDateTime now = LocalDateTime.now();

        dsl.insertInto(NOTIFICATION_EVENT)
                .columns(NOTIFICATION_EVENT.ID, NOTIFICATION_EVENT.EVENT_TYPE, NOTIFICATION_EVENT.SUBJECT_ID, NOTIFICATION_EVENT.PAYLOAD, NOTIFICATION_EVENT.CREATED_AT, NOTIFICATION_EVENT.EVENT_TENANT, NOTIFICATION_EVENT.EVENT_SCOPE)
                .values(eventId, eventKey, userId, NotificationPayloadJson.toJson(payload), now, tenantId, "TENANT")
                .execute();

        var templateCode = NotificationTemplateCode.fromEventType(eventKey);
        var rendered = renderingService.render(templateCode, eventKey, userId, payload);

        for (String channel : effectiveChannels) {
            deliver(eventId, eventDef, tenantId, userId, channel, rendered.subject(), rendered.body(), payload);
        }
    }

    private void deliver(String eventId, NotificationEventDefinition definition, String tenantId, String userId,
            String channel, String subject, String body, Map<String, Object> payload) {
        String eventKey = definition.eventKey();
        String deliveryId = ("ndr_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        LocalDateTime now = LocalDateTime.now();

        dsl.insertInto(NOTIFICATION_DELIVERY_RECORD)
                .columns(NOTIFICATION_DELIVERY_RECORD.ID, NOTIFICATION_DELIVERY_RECORD.EVENT_ID, NOTIFICATION_DELIVERY_RECORD.EVENT_KEY, NOTIFICATION_DELIVERY_RECORD.TENANT_ID, NOTIFICATION_DELIVERY_RECORD.USER_ID,
                        NOTIFICATION_DELIVERY_RECORD.CHANNEL_TYPE, NOTIFICATION_DELIVERY_RECORD.STATUS, NOTIFICATION_DELIVERY_RECORD.ATTEMPTS,
                        NOTIFICATION_DELIVERY_RECORD.PAYLOAD_REDACTED, NOTIFICATION_DELIVERY_RECORD.CREATED_AT)
                .values(deliveryId, eventId, eventKey, tenantId, userId,
                        channel, "PENDING", 0,
                        body != null && body.length() > 200 ? body.substring(0, 200) : body,
                        now)
                .execute();

        audit.record("SYSTEM", "NOTIFICATION_DELIVERY_CREATED", "NOTIFICATION",
                "DELIVERY_RECORD", deliveryId,
                Map.of("eventKey", eventKey, "userId", userId, "channel", channel));

        DeliveryResult result;
        if ("IN_APP".equals(channel)) {
            var item = inboxService.createInboxItem(userId, eventKey, mapSeverityToType(definition.severity()),
                    subject, body, payload != null ? (String) payload.get("link") : null,
                    payload != null ? (String) payload.get("actorId") : null,
                    payload != null ? (String) payload.get("resourceType") : null,
                    payload != null ? (String) payload.get("resourceId") : null);
            result = new DeliveryResult("DELIVERED", "Inbox item persisted", item.id());
        } else {
            var meta = new java.util.HashMap<String, Object>();
            meta.put("novuWorkflowId", definition.novuWorkflowId());
            meta.put("subscriberId", userId);
            var command = new DeliveryCommand(eventId, channel, subject != null ? subject : eventKey,
                    body != null ? body : NotificationPayloadJson.toJson(payload), meta);
            try {
                result = providerRouter.route(command);
            } catch (RuntimeException uncertain) {
                log.warn("Notification reply unconfirmed for deliveryId={}", deliveryId);
                result = new DeliveryResult("UNCERTAIN", "Unconfirmed reply");
            }
        }

        var record = NOTIFICATION_DELIVERY_RECORD;
        String status = result.status();
        boolean failed = "FAILED".equals(status);
        boolean unavailable = "UNAVAILABLE".equals(status);
        boolean accepted = "ACCEPTED".equals(status) || "DELIVERED".equals(status);
        var recorded = LocalDateTime.now();
        // Receipt or audit errors must never turn an accepted send into a retryable transport failure.
        int updated = dsl.update(record)
                .set(record.STATUS, status)
                .set(record.ATTEMPTS, unavailable ? 0 : 1)
                .set(record.SENT_AT, accepted ? recorded : (LocalDateTime) null)
                .set(record.FAILED_AT, failed ? recorded : (LocalDateTime) null)
                .set(record.PROVIDER_MESSAGE_ID, result.providerMessageId())
                .set(record.ERROR_CODE, accepted ? null : "NOTIFICATION_DELIVERY_" + status)
                .where(record.ID.eq(deliveryId).and(record.TENANT_ID.eq(tenantId))
                        .and(record.EVENT_ID.eq(eventId)).and(record.STATUS.eq("PENDING")))
                .execute();
        if (updated != 1) throw new IllegalStateException("Notification receipt not recorded");
        audit.record("SYSTEM", "NOTIFICATION_DELIVERY_" + status, "NOTIFICATION",
                "DELIVERY_RECORD", deliveryId, Map.of("eventKey", eventKey, "userId", userId, "channel", channel));
    }

    private String mapSeverityToType(String severity) {
        if (severity == null) return "INFO";
        return switch (severity) {
            case "WARNING" -> "WARNING";
            case "ERROR" -> "ERROR";
            case "CRITICAL" -> "ERROR";
            default -> "INFO";
        };
    }
}
