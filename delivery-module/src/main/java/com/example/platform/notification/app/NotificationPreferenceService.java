package com.example.platform.notification.app;

import static com.example.platform.typedschema.jooq.generated.notification.tables.NotificationPreference.NOTIFICATION_PREFERENCE;

import com.example.platform.notification.domain.NotificationPreference;
import com.example.platform.auditcontract.api.AuditPort;
import com.example.platform.shared.web.TenantGuard;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.LinkedHashMap;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Service;

@Service
public class NotificationPreferenceService {
    private static final Map<String, Boolean> DEFAULT_CHANNELS =
            Map.of("IN_APP", true, "EMAIL", true, "SMS", false, "WEBHOOK", false);

    private final DSLContext dsl;
    private final AuditPort audit;

    public NotificationPreferenceService(DSLContext dsl, AuditPort audit) {
        this.dsl = dsl;
        this.audit = audit;
    }

    public NotificationPreference getPreferences(String userId) {
        String tenantId = TenantGuard.requireTenantId();
        var scope = NOTIFICATION_PREFERENCE.TENANT_ID.eq(tenantId).and(NOTIFICATION_PREFERENCE.USER_ID.eq(userId));
        var current = dsl.selectFrom(NOTIFICATION_PREFERENCE).where(scope).fetchOne();
        if (current != null) return mapRecord(current);

        var inserted = dsl.insertInto(NOTIFICATION_PREFERENCE)
                .set(defaults(tenantId, userId, LocalDateTime.now(ZoneOffset.UTC)))
                .onConflict(NOTIFICATION_PREFERENCE.TENANT_ID, NOTIFICATION_PREFERENCE.USER_ID)
                .doNothing().returning().fetchOne();
        // A concurrent update takes precedence over lazy defaults.
        return mapRecord(inserted != null ? inserted : dsl.selectFrom(NOTIFICATION_PREFERENCE).where(scope).fetchSingle());
    }

    public NotificationPreference updatePreferences(String userId, Boolean globalEnabled,
            Map<String, Boolean> channelEnabled, Map<String, Boolean> eventEnabled,
            String quietHoursStart, String quietHoursEnd, String quietHoursTimezone,
            String digestMode, Boolean criticalOverride) {
        String tenantId = TenantGuard.requireTenantId();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        // Only supplied fields participate in the conflict update. A supplied map replaces that map.
        var patch = new LinkedHashMap<org.jooq.Field<?>, Object>();
        patch.put(NOTIFICATION_PREFERENCE.UPDATED_AT, now);
        if (globalEnabled != null) patch.put(NOTIFICATION_PREFERENCE.GLOBAL_ENABLED, globalEnabled);
        if (channelEnabled != null) patch.put(NOTIFICATION_PREFERENCE.CHANNEL_ENABLED, NotificationPayloadJson.toJson(channelEnabled));
        if (eventEnabled != null) patch.put(NOTIFICATION_PREFERENCE.EVENT_ENABLED, NotificationPayloadJson.toJson(eventEnabled));
        if (quietHoursStart != null) patch.put(NOTIFICATION_PREFERENCE.QUIET_HOURS_START, quietHoursStart);
        if (quietHoursEnd != null) patch.put(NOTIFICATION_PREFERENCE.QUIET_HOURS_END, quietHoursEnd);
        if (quietHoursTimezone != null) patch.put(NOTIFICATION_PREFERENCE.QUIET_HOURS_TIMEZONE, quietHoursTimezone);
        if (digestMode != null) patch.put(NOTIFICATION_PREFERENCE.DIGEST_MODE, digestMode);
        if (criticalOverride != null) patch.put(NOTIFICATION_PREFERENCE.CRITICAL_OVERRIDE, criticalOverride);

        var insert = defaults(tenantId, userId, now);
        insert.putAll(patch);
        var result = dsl.insertInto(NOTIFICATION_PREFERENCE).set(insert)
                .onConflict(NOTIFICATION_PREFERENCE.TENANT_ID, NOTIFICATION_PREFERENCE.USER_ID)
                .doUpdate().set(patch).returning().fetchSingle(this::mapRecord);
        audit.record("USER", "NOTIFICATION_PREFERENCE_UPDATED", "NOTIFICATION",
                "PREFERENCE", userId, Map.of("userId", userId, "globalEnabled", result.globalEnabled(),
                        "digestMode", result.digestMode(), "criticalOverride", result.criticalOverride()));
        return result;
    }

    private static Map<org.jooq.Field<?>, Object> defaults(String tenantId, String userId, LocalDateTime now) {
        // The remaining defaults (including global and critical flags) are owned by the table.
        var initial = new LinkedHashMap<org.jooq.Field<?>, Object>();
        initial.put(NOTIFICATION_PREFERENCE.ID, "npr_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        initial.put(NOTIFICATION_PREFERENCE.TENANT_ID, tenantId);
        initial.put(NOTIFICATION_PREFERENCE.USER_ID, userId);
        initial.put(NOTIFICATION_PREFERENCE.CHANNEL_ENABLED, NotificationPayloadJson.toJson(DEFAULT_CHANNELS));
        initial.put(NOTIFICATION_PREFERENCE.CREATED_AT, now);
        initial.put(NOTIFICATION_PREFERENCE.UPDATED_AT, now);
        return initial;
    }

    private NotificationPreference mapRecord(Record rec) {
        String channelEnabledRaw = rec.get(NOTIFICATION_PREFERENCE.CHANNEL_ENABLED);
        Map<String, Boolean> channelEnabled = channelEnabledRaw != null && !channelEnabledRaw.isBlank()
                ? NotificationPayloadJson.fromJson(channelEnabledRaw, Map.class) : Map.of();

        String eventEnabledRaw = rec.get(NOTIFICATION_PREFERENCE.EVENT_ENABLED);
        Map<String, Boolean> eventEnabled = eventEnabledRaw != null && !eventEnabledRaw.isBlank()
                ? NotificationPayloadJson.fromJson(eventEnabledRaw, Map.class) : Map.of();

        LocalDateTime createdAtLdt = rec.get(NOTIFICATION_PREFERENCE.CREATED_AT);
        LocalDateTime updatedAtLdt = rec.get(NOTIFICATION_PREFERENCE.UPDATED_AT);

        return new NotificationPreference(
                rec.get(NOTIFICATION_PREFERENCE.ID),
                rec.get(NOTIFICATION_PREFERENCE.TENANT_ID),
                rec.get(NOTIFICATION_PREFERENCE.USER_ID),
                Boolean.TRUE.equals(rec.get(NOTIFICATION_PREFERENCE.GLOBAL_ENABLED)),
                channelEnabled,
                eventEnabled,
                rec.get(NOTIFICATION_PREFERENCE.QUIET_HOURS_START),
                rec.get(NOTIFICATION_PREFERENCE.QUIET_HOURS_END),
                rec.get(NOTIFICATION_PREFERENCE.QUIET_HOURS_TIMEZONE),
                rec.get(NOTIFICATION_PREFERENCE.DIGEST_MODE),
                Boolean.TRUE.equals(rec.get(NOTIFICATION_PREFERENCE.CRITICAL_OVERRIDE)),
                createdAtLdt != null ? createdAtLdt.atOffset(ZoneOffset.UTC) : null,
                updatedAtLdt != null ? updatedAtLdt.atOffset(ZoneOffset.UTC) : null
        );
    }
}
