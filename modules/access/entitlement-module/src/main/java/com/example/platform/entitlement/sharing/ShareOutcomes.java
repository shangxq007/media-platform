package com.example.platform.entitlement.sharing;

import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.entitlement.api.sharing.GrantLedger.Outcome;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import com.example.platform.entitlement.api.collaboration.ShareOperation;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import static com.example.platform.typedschema.jooq.generated.entitlement.tables.ShareOperationResult.SHARE_OPERATION_RESULT;
import static com.example.platform.typedschema.jooq.generated.entitlement.tables.ShareConfirmation.SHARE_CONFIRMATION;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Durable receipts, scoped by the authenticated service. No permission is stored or inferred here. */
final class ShareOutcomes {
    private static final Duration WINDOW = Duration.ofDays(7);
    private static final Pattern KEY = Pattern.compile(
            "[0-9]{13}-[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}");
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final DSLContext db;

    private static Outcome committed(ShareOperation operation, String grant, Instant time) {
        return new Outcome(operation.receiptCode(), "COMMITTED", grant, time);
    }

    ShareOutcomes(JdbcTemplate jdbc, Clock clock, DSLContext db) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.db = db;
    }

    private record Entry(String digest, Outcome receipt) {}

    private Optional<Entry> lookup(CanonicalActor actor, String key) {
        if (!KEY.matcher(key).matches()) {
            throw new PlatformException(CommonErrorCode.INVALID_REQUEST, "Invalid sharing operation ID");
        }
        var t = SHARE_OPERATION_RESULT;
        return db.select(t.REQUEST_DIGEST, t.OPERATION_KIND, t.GRANT_ID, t.COMPLETED_AT).from(t).where(t.TENANT_ID.eq(actor.tenantId()), t.ACTOR_ID.eq(actor.actorId()),
                        t.OPERATION_ID.eq(key))
                .fetchOptional(row -> new Entry(row.get(t.REQUEST_DIGEST),
                        committed(ShareOperation.receiptOperation(row.get(t.OPERATION_KIND)),
                                row.get(t.GRANT_ID), row.get(t.COMPLETED_AT))))
                .filter(entry -> clock.instant().isBefore(entry.receipt.completedAt().plus(WINDOW)));
    }

    Optional<Outcome> read(CanonicalActor actor, String key) {
        return lookup(actor, key).map(Entry::receipt);
    }

    // Serialize identical intents before the READ COMMITTED lookup, including
    // on a first write. A hash collision can only cause extra waiting. The
    // full primary key protects the transaction even at stronger isolation.
    Outcome commit(CanonicalActor actor, String key, ShareOperation action,
                                         Supplier<String> mutate, String... command) {
        String tenant = actor.tenantId();
        String user = actor.actorId();
        String digest = fingerprint(command);
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                rs -> { rs.next(); }, fingerprint(tenant, user, key));
        var existing = lookup(actor, key);
        if (existing.isPresent()) {
            var entry = existing.get();
            if (!entry.receipt.action().equals(action.receiptCode()) || !entry.digest.equals(digest)) {
                throw new PlatformException(CommonErrorCode.CONFLICT, "Sharing operation ID already used");
            }
            // Never resolve a replacement object or replay an earlier grant.
            return entry.receipt;
        }

        // The client prefix only restricts new submissions after cleanup.
        // The server completion time alone determines visibility and replay.
        var initiated = Instant.ofEpochMilli(Long.parseLong(key.substring(0, 13)));
        var now = clock.instant();
        if (initiated.isBefore(now.minusSeconds(600)) || initiated.isAfter(now.plusSeconds(120))) {
            throw new PlatformException(CommonErrorCode.CONFLICT, "Sharing outcome unknown, do not resubmit");
        }
        String grant = mutate.get();
        var completed = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var t = SHARE_OPERATION_RESULT;
        var c = SHARE_CONFIRMATION;
        int written = db.insertInto(t, t.TENANT_ID, t.ACTOR_ID, t.OPERATION_ID, t.OPERATION_KIND,
                        t.REQUEST_DIGEST, t.GRANT_ID, t.CONFIRMATION_REVISION, t.SOURCE_INSTANCE, t.COMPLETED_AT)
                .select(db.select(c.TENANT_ID, c.GRANTOR_ID, DSL.val(key), DSL.val(action.receiptCode()),
                                DSL.val(digest), c.GRANT_ID, c.REVISION, c.SOURCE_INSTANCE, DSL.val(completed))
                        .from(c).where(c.TENANT_ID.eq(tenant), c.GRANTOR_ID.eq(user), c.GRANT_ID.eq(grant))
                        .orderBy(c.REVISION.desc()).limit(1)).execute();
        if (written != 1) throw new IllegalStateException("Missing sharing confirmation");
        return committed(action, grant, completed);
    }

    int purgeExpired() {
        var t = SHARE_OPERATION_RESULT;
        return db.deleteFrom(t).where(DSL.row(t.TENANT_ID, t.ACTOR_ID, t.OPERATION_ID)
                .in(db.select(t.TENANT_ID, t.ACTOR_ID, t.OPERATION_ID).from(t)
                        .where(t.COMPLETED_AT.le(clock.instant().minus(WINDOW)))
                        .orderBy(t.COMPLETED_AT).limit(1000))).execute();
    }

    private static String fingerprint(String... fields) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                hash.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                hash.update(bytes);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
