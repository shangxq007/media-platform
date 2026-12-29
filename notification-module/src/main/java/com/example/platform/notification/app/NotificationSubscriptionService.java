package com.example.platform.notification.app;

import static com.example.platform.typedschema.jooq.generated.notification.tables.NotificationSubscription.NOTIFICATION_SUBSCRIPTION;

import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.notification.domain.NotificationSubscription;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantGuard;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jooq.DSLContext;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class NotificationSubscriptionService {
    private static final List<String> DEFAULT_CHANNELS = List.of("IN_APP", "EMAIL");

    private final DSLContext dsl;
    private final AuditPort audit;
    private final NotificationEventCatalogService catalogService;

    public NotificationSubscriptionService(DSLContext dsl, AuditPort audit,
            NotificationEventCatalogService catalogService) {
        this.dsl = dsl;
        this.audit = audit;
        this.catalogService = catalogService;
    }

    private static org.jooq.Condition ownedBy(String userId) {
        return NOTIFICATION_SUBSCRIPTION.TENANT_ID.eq(TenantGuard.requireTenantId())
                .and(NOTIFICATION_SUBSCRIPTION.USER_ID.eq(userId))
                .and(NOTIFICATION_SUBSCRIPTION.WORKSPACE_ID.isNull());
    }

    public List<NotificationSubscription> listUserSubscriptions(String userId) {
        return dsl.select()
                .from(NOTIFICATION_SUBSCRIPTION)
                .where(ownedBy(userId))
                .orderBy(NOTIFICATION_SUBSCRIPTION.EVENT_KEY)
                .fetch(this::mapRecord);
    }

    public List<NotificationSubscription> listSubscribableEvents(String userId) {
        var events = catalogService.listUserConfigurableEvents();
        var saved = subscriptions(dsl, userId, events.stream().map(event -> event.eventKey()).toList());
        return events.stream().map(event -> {
            var current = saved.get(event.eventKey());
            return current != null ? current : new NotificationSubscription(
                    null, null, null, userId, event.eventKey(), event.defaultEnabled(), event.supportedChannels(),
                    "IMMEDIATE", Map.of(), null, null, null, null, null);
        }).toList();
    }

    public Optional<NotificationSubscription> findSubscription(String userId, String eventKey) {
        var rec = dsl.select()
                .from(NOTIFICATION_SUBSCRIPTION)
                .where(ownedBy(userId))
                .and(NOTIFICATION_SUBSCRIPTION.EVENT_KEY.eq(eventKey))
                .fetchOne();
        return Optional.ofNullable(rec).map(this::mapRecord);
    }

    public NotificationSubscription upsertSubscription(String userId, String key, boolean enabled, List<String> channels) {
        return save(userId, List.of(new Change(key, enabled, channels)), Mode.UPSERT).getFirst();
    }

    NotificationSubscription createSubscription(String userId, String key, boolean enabled, List<String> channels) {
        return save(userId, List.of(new Change(key, enabled, channels)), Mode.CREATE).getFirst();
    }

    NotificationSubscription updateSubscription(String userId, String key, boolean enabled, List<String> channels) {
        return save(userId, List.of(new Change(key, enabled, channels)), Mode.UPDATE).getFirst();
    }

    public List<NotificationSubscription> batchUpdate(String userId, List<Map<String, Object>> updates) {
        return save(userId, updates.stream().map(Change::parse).toList(), Mode.UPSERT);
    }

    private enum Mode { CREATE, UPDATE, UPSERT }

    private record Change(String key, boolean enabled, List<String> channels) {
        static Change parse(Map<String, Object> input) {
            if (input == null || !(input.get("eventKey") instanceof String key) || key.isBlank()
                    || !(input.get("enabled") instanceof Boolean enabled)) {
                throw new PlatformException(CommonErrorCode.INVALID_REQUEST, "Expected eventKey and enabled");
            }
            Object raw = input.get("channels");
            if (raw == null) return new Change(key, enabled, null);
            if (!(raw instanceof List<?> items) || !items.stream().allMatch(String.class::isInstance)) {
                throw new PlatformException(NotificationErrorCodes.CHANNEL_UNSUPPORTED, "Expected channel names");
            }
            return new Change(key, enabled, items.stream().map(String.class::cast).toList());
        }
    }

    private List<NotificationSubscription> save(String userId, List<Change> changes, Mode mode) {
        String tenant = TenantGuard.requireTenantId();
        var keys = changes.stream().map(Change::key).distinct().toList();
        catalogService.init();
        return dsl.transactionResult(config -> {
            DSLContext tx = config.dsl();
            // V1 has no unique key for personal subscriptions. Serialize first inserts as well as edits.
            tx.fetch("select pg_advisory_xact_lock(hashtextextended(?, 0))",
                    "notification-subscription:" + tenant + ":" + userId);
            var events = catalogService.lockDefinitions(tx, keys);
            for (Change change : changes) {
                var event = events.get(change.key());
                if (event == null || !event.subscribable()) {
                    throw new PlatformException(NotificationErrorCodes.EVENT_NOT_SUBSCRIBABLE,
                            "Event is not subscribable: " + change.key());
                }
                if (event.critical() && !change.enabled()) {
                    throw new PlatformException(NotificationErrorCodes.CRITICAL_CANNOT_DISABLE,
                            "Critical event cannot be disabled: " + change.key());
                }
                if (change.channels() != null && change.channels().stream()
                        .anyMatch(channel -> channel == null || !event.supportedChannels().contains(channel))) {
                    throw new PlatformException(NotificationErrorCodes.CHANNEL_UNSUPPORTED, "Unsupported event channel");
                }
            }
            var saved = subscriptions(tx, userId, keys);
            return changes.stream().map(change -> {
                var previous = saved.get(change.key());
                if (previous == null && mode == Mode.UPDATE) {
                    throw new PlatformException(NotificationErrorCodes.SUBSCRIPTION_NOT_FOUND,
                            "Subscription not found for event: " + change.key());
                }
                if (previous != null && mode == Mode.CREATE) {
                    throw new PlatformException(CommonErrorCode.CONFLICT, "Subscription already exists");
                }
                var result = persist(tx, tenant, userId, change, previous);
                saved.put(change.key(), result);
                return result;
            }).toList();
        });
    }

    private Map<String, NotificationSubscription> subscriptions(DSLContext tx, String userId, List<String> keys) {
        return tx.selectFrom(NOTIFICATION_SUBSCRIPTION).where(ownedBy(userId))
                .and(NOTIFICATION_SUBSCRIPTION.EVENT_KEY.in(keys))
                .fetchMap(NOTIFICATION_SUBSCRIPTION.EVENT_KEY, this::mapRecord);
    }

    private NotificationSubscription persist(DSLContext tx, String tenant, String userId, Change change,
            NotificationSubscription previous) {
        var channels = change.channels();
        if (channels == null || channels.isEmpty()) channels = previous == null ? DEFAULT_CHANNELS : previous.channels();
        String json = NotificationPayloadJson.toJson(channels);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        NotificationSubscription result;
        if (previous == null) {
            result = tx.insertInto(NOTIFICATION_SUBSCRIPTION)
                    .set(NOTIFICATION_SUBSCRIPTION.ID, "nsu_" + UUID.randomUUID().toString().replace("-", ""))
                    .set(NOTIFICATION_SUBSCRIPTION.TENANT_ID, tenant)
                    .set(NOTIFICATION_SUBSCRIPTION.USER_ID, userId)
                    .set(NOTIFICATION_SUBSCRIPTION.EVENT_KEY, change.key())
                    .set(NOTIFICATION_SUBSCRIPTION.ENABLED, change.enabled())
                    .set(NOTIFICATION_SUBSCRIPTION.CHANNELS, json)
                    .set(NOTIFICATION_SUBSCRIPTION.FREQUENCY, "IMMEDIATE")
                    .set(NOTIFICATION_SUBSCRIPTION.CREATED_AT, now)
                    .set(NOTIFICATION_SUBSCRIPTION.UPDATED_AT, now)
                    .returning().fetchSingle(this::mapRecord);
        } else {
            result = tx.update(NOTIFICATION_SUBSCRIPTION)
                    .set(NOTIFICATION_SUBSCRIPTION.ENABLED, change.enabled())
                    .set(NOTIFICATION_SUBSCRIPTION.CHANNELS, json)
                    .set(NOTIFICATION_SUBSCRIPTION.UPDATED_AT, now)
                    .where(ownedBy(userId).and(NOTIFICATION_SUBSCRIPTION.ID.eq(previous.subscriptionId())))
                    .returning().fetchSingle(this::mapRecord);
        }
        audit.record("USER", previous == null ? "NOTIFICATION_SUBSCRIPTION_CREATED" : "NOTIFICATION_SUBSCRIPTION_UPDATED",
                "NOTIFICATION", "SUBSCRIPTION", result.subscriptionId(),
                Map.of("userId", userId, "eventKey", change.key(), "enabled", change.enabled()));
        return result;
    }

    private NotificationSubscription mapRecord(org.jooq.Record rec) {
        String channelsRaw = rec.get(NOTIFICATION_SUBSCRIPTION.CHANNELS);
        List<String> channels = channelsRaw != null && !channelsRaw.isBlank()
                ? NotificationPayloadJson.fromJson(channelsRaw, List.class) : DEFAULT_CHANNELS;

        String filtersRaw = rec.get(NOTIFICATION_SUBSCRIPTION.FILTERS);
        Map<String, String> filters = filtersRaw != null && !filtersRaw.isBlank()
                ? NotificationPayloadJson.fromJson(filtersRaw, Map.class) : Map.of();

        return new NotificationSubscription(
                rec.get(NOTIFICATION_SUBSCRIPTION.ID),
                rec.get(NOTIFICATION_SUBSCRIPTION.TENANT_ID),
                rec.get(NOTIFICATION_SUBSCRIPTION.WORKSPACE_ID),
                rec.get(NOTIFICATION_SUBSCRIPTION.USER_ID),
                rec.get(NOTIFICATION_SUBSCRIPTION.EVENT_KEY),
                Boolean.TRUE.equals(rec.get(NOTIFICATION_SUBSCRIPTION.ENABLED)),
                channels,
                rec.get(NOTIFICATION_SUBSCRIPTION.FREQUENCY),
                filters,
                rec.get(NOTIFICATION_SUBSCRIPTION.QUIET_HOURS_START),
                rec.get(NOTIFICATION_SUBSCRIPTION.QUIET_HOURS_END),
                rec.get(NOTIFICATION_SUBSCRIPTION.QUIET_HOURS_TIMEZONE),
                rec.get(NOTIFICATION_SUBSCRIPTION.CREATED_AT) != null ? rec.get(NOTIFICATION_SUBSCRIPTION.CREATED_AT).atOffset(ZoneOffset.UTC) : null,
                rec.get(NOTIFICATION_SUBSCRIPTION.UPDATED_AT) != null ? rec.get(NOTIFICATION_SUBSCRIPTION.UPDATED_AT).atOffset(ZoneOffset.UTC) : null
        );
    }

}
