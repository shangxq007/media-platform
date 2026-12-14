package com.example.platform.web.collaboration;

import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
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

    ShareOutcomes(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    private record Entry(String digest, SharedResourceService.Receipt receipt) {}

    private Optional<Entry> lookup(CanonicalActor actor, String key) {
        if (!KEY.matcher(key).matches()) {
            throw new PlatformException(CommonErrorCode.INVALID_REQUEST, "Invalid sharing operation ID");
        }
        return jdbc.query("""
                SELECT request_digest, operation_kind, grant_id, completed_at
                FROM entitlement.share_operation_result
                WHERE tenant_id=? AND actor_id=? AND operation_id=?
                """, (row, n) -> new Entry(row.getString(1), new SharedResourceService.Receipt(
                        row.getString(2), "COMMITTED", row.getString(3), row.getTimestamp(4).toInstant())),
                actor.tenantId(), actor.actorId(), key).stream().findFirst()
                .filter(entry -> clock.instant().isBefore(entry.receipt.completedAt().plus(WINDOW)));
    }

    Optional<SharedResourceService.Receipt> read(CanonicalActor actor, String key) {
        return lookup(actor, key).map(Entry::receipt);
    }

    // Serialize identical intents before the READ COMMITTED lookup, including
    // on a first write. A hash collision can only cause extra waiting. The
    // full primary key protects the transaction even at stronger isolation.
    SharedResourceService.Receipt commit(CanonicalActor actor, String key, String action,
                                         Supplier<String> mutate, String... command) {
        String tenant = actor.tenantId();
        String user = actor.actorId();
        String digest = fingerprint(command);
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                rs -> { rs.next(); }, fingerprint(tenant, user, key));
        var existing = lookup(actor, key);
        if (existing.isPresent()) {
            var entry = existing.get();
            if (!entry.receipt.action().equals(action) || !entry.digest.equals(digest)) {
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
        int written = jdbc.update("""
                INSERT INTO entitlement.share_operation_result
                    (tenant_id, actor_id, operation_id, operation_kind, request_digest,
                     grant_id, confirmation_revision, source_instance, completed_at)
                SELECT tenant_id, grantor_id, ?, ?, ?, grant_id, revision, source_instance, ?
                FROM entitlement.share_confirmation
                WHERE tenant_id=? AND grantor_id=? AND grant_id=?
                ORDER BY revision DESC LIMIT 1
                """, key, action, digest, Timestamp.from(completed), tenant, user, grant);
        if (written != 1) throw new IllegalStateException("Missing sharing confirmation");
        return new SharedResourceService.Receipt(action, "COMMITTED", grant, completed);
    }

    // Bounded maintenance, independent of strict read-time expiration.
    int purgeExpired() {
        return jdbc.update("""
                DELETE FROM entitlement.share_operation_result WHERE (tenant_id, actor_id, operation_id) IN (
                    SELECT tenant_id, actor_id, operation_id FROM entitlement.share_operation_result
                    WHERE completed_at <= ? ORDER BY completed_at LIMIT 1000
                )
                """, Timestamp.from(clock.instant().minus(WINDOW)));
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
