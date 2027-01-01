package com.example.platform.identity.app;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;
import static com.example.platform.typedschema.jooq.generated.identity.tables.ApiKey.API_KEY;


@Repository
public class ApiKeyRepository {

    private final DSLContext dsl;

    public ApiKeyRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public ApiKeyRecord save(ApiKeyRecord record) {
        insert(record, false);
        return record;
    }

    void bootstrap(ApiKeyRecord configured) {
        if (insert(configured, true) == 1) return;
        var existing = findByHashedKey(configured.hashedKey());
        if (existing.isEmpty() || !existing.get().tenantId().equals(configured.tenantId())
                || !existing.get().principal().equals(configured.principal())) {
            throw new IllegalStateException("Configured identity conflicts with a stored binding");
        }
        // Never reactivate a revoked binding or replace its observed timestamps on restart.
    }

    private int insert(ApiKeyRecord record, boolean configured) {
        var row = dsl.insertInto(API_KEY)
                .columns(API_KEY.ID, API_KEY.TENANT_ID, API_KEY.FINGERPRINT,
                        API_KEY.HASHED_KEY, API_KEY.PRINCIPAL, API_KEY.CREATED_AT,
                        API_KEY.LAST_USED_AT, API_KEY.REVOKED_AT)
                .values(record.id(), record.tenantId(), record.fingerprint(),
                        record.hashedKey(), record.principal(), toLocal(record.createdAt()),
                        toLocal(record.lastUsedAt()), toLocal(record.revokedAt()));
        return configured ? row.onConflict(API_KEY.HASHED_KEY).doNothing().execute() : row.execute();
    }

    public Optional<ApiKeyRecord> findByHashedKey(String hashedKey) {
        Record record = dsl.select()
                .from(API_KEY)
                .where(API_KEY.HASHED_KEY.eq(hashedKey).and(API_KEY.TENANT_ID.isNotNull()))
                .fetchOne();
        return Optional.ofNullable(record).map(this::mapRecord);
    }

    public Optional<ApiKeyRecord> findByFingerprint(String fingerprint) {
        // The short display value is not unique. Ambiguity cannot identify a record.
        var matches = dsl.select().from(API_KEY).where(API_KEY.FINGERPRINT.eq(fingerprint)).limit(2).fetch();
        if (matches.size() != 1) return Optional.empty();
        Record row = matches.getFirst();
        return row.get(API_KEY.TENANT_ID) == null ? Optional.empty() : Optional.of(mapRecord(row));
    }

    public List<ApiKeyRecord> findByTenant(String tenantId) {
        return dsl.select().from(API_KEY).where(API_KEY.TENANT_ID.eq(tenantId))
                .orderBy(API_KEY.CREATED_AT.desc(), API_KEY.ID).fetch(this::mapRecord);
    }

    record Counts(int total, long revoked) {}

    Counts counts(String tenantId) {
        return dsl.select(DSL.count(), DSL.count(API_KEY.REVOKED_AT))
                .from(API_KEY).where(API_KEY.TENANT_ID.eq(tenantId))
                .fetchSingle(row -> new Counts(row.value1(), row.value2()));
    }

    List<String> activePrincipals(String tenantId) {
        return dsl.select(API_KEY.PRINCIPAL).from(API_KEY)
                .where(API_KEY.TENANT_ID.eq(tenantId).and(API_KEY.REVOKED_AT.isNull()))
                .groupBy(API_KEY.PRINCIPAL)
                .orderBy(DSL.max(API_KEY.CREATED_AT).desc(), API_KEY.PRINCIPAL)
                .fetch(API_KEY.PRINCIPAL);
    }

    public void updateLastUsedAt(String hashedKey, OffsetDateTime lastUsedAt) {
        dsl.update(API_KEY)
                .set(API_KEY.LAST_USED_AT, toLocal(lastUsedAt.toInstant()))
                .where(API_KEY.HASHED_KEY.eq(hashedKey).and(API_KEY.REVOKED_AT.isNull()))
                .execute();
    }

    public boolean updateRevokedAt(String hashedKey, OffsetDateTime revokedAt) {
        return dsl.update(API_KEY)
                .set(API_KEY.REVOKED_AT, toLocal(revokedAt.toInstant()))
                .where(API_KEY.HASHED_KEY.eq(hashedKey).and(API_KEY.REVOKED_AT.isNull()))
                .execute() == 1;
    }

    private static LocalDateTime toLocal(Instant instant) {
        return instant != null ? LocalDateTime.ofInstant(instant, ZoneOffset.UTC) : null;
    }

    private ApiKeyRecord mapRecord(Record record) {
        var lastUsed = record.get(API_KEY.LAST_USED_AT);
        var revoked = record.get(API_KEY.REVOKED_AT);
        return new ApiKeyRecord(record.get(API_KEY.ID), record.get(API_KEY.TENANT_ID),
                record.get(API_KEY.FINGERPRINT), record.get(API_KEY.HASHED_KEY), record.get(API_KEY.PRINCIPAL),
                record.get(API_KEY.CREATED_AT).toInstant(ZoneOffset.UTC),
                lastUsed == null ? null : lastUsed.toInstant(ZoneOffset.UTC),
                revoked == null ? null : revoked.toInstant(ZoneOffset.UTC));
    }
}
